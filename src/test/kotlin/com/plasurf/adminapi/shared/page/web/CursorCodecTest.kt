package com.plasurf.adminapi.shared.page.web

import com.plasurf.adminapi.shared.page.CursorScope
import com.plasurf.adminapi.shared.page.InvalidCursorException
import com.plasurf.adminapi.shared.page.TimeIdCursorKey
import com.plasurf.adminapi.shared.page.TimeIdPosition
import com.plasurf.adminapi.shared.page.TimeKindIdCursorKey
import com.plasurf.adminapi.shared.page.TimeKindIdPosition
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.Instant
import java.util.Base64
import java.util.UUID

// plasurf-docs design/api/README.md "페이지 조회": 다른 경로·조회 조건·접근 주체에 발급된 커서와 잘못된 커서는 400 INVALID_CURSOR
class CursorCodecTest {
    private val codec = CursorCodec()
    private val viewer = UUID.randomUUID().toString()
    private val scope = CursorScope("admins", mapOf("email" to "a@example.com"), viewer)
    private val position = TimeIdPosition(Instant.parse("2026-12-15T05:00:00.123456Z"), UUID.randomUUID())

    private fun raw(json: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray())

    private fun valid(
        key: String = """{"at":"${position.at}","id":"${position.id}"}""",
        extra: String = "",
    ) = """{"v":1,"r":"admins","c":{"email":"a@example.com"},"p":"$viewer","k":$key$extra}"""

    @Test
    @DisplayName("만든 커서를 같은 범위로 읽으면 같은 위치가 되고, 커서가 없으면 첫 페이지다")
    fun roundTrips() {
        val cursor = codec.encode(scope, TimeIdCursorKey, position)

        assertThat(cursor).doesNotContain("=").doesNotContain("+").doesNotContain("/")
        assertThat(codec.decode(cursor, scope, TimeIdCursorKey)).isEqualTo(position)
        assertThat(codec.decode(null, scope, TimeIdCursorKey)).isNull()
    }

    @Test
    @DisplayName("다른 경로, 다른 조회 조건, 다른 접근 주체로 읽으면 INVALID_CURSOR다")
    fun rejectsOtherScopes() {
        val cursor = codec.encode(scope, TimeIdCursorKey, position)

        listOf(
            scope.copy(route = "admins/x/role-assignments"),
            scope.copy(conditions = emptyMap()),
            scope.copy(conditions = mapOf("email" to "b@example.com")),
            scope.copy(viewer = UUID.randomUUID().toString()),
        ).forEach { other ->
            assertThatThrownBy { codec.decode(cursor, other, TimeIdCursorKey) }.isInstanceOf(InvalidCursorException::class.java)
        }
    }

    @Test
    @DisplayName("서버가 만든 모양과 같은 JSON은 받고, 필드 순서가 달라도 같다")
    fun acceptsServerShape() {
        val reordered =
            """{"k":{"id":"${position.id}","at":"${position.at}"},"p":"$viewer",""" +
                """"c":{"email":"a@example.com"},"r":"admins","v":1}"""

        assertThat(codec.decode(raw(valid()), scope, TimeIdCursorKey)).isEqualTo(position)
        assertThat(codec.decode(raw(reordered), scope, TimeIdCursorKey)).isEqualTo(position)
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("서버가 만든 모양이 아니면 INVALID_CURSOR다")
    @ValueSource(
        strings = [
            "not-base64!!",
            "e30",
            "bnVsbA",
            "W10",
        ],
    )
    fun rejectsMalformedEncoding(cursor: String) {
        assertThatThrownBy { codec.decode(cursor, scope, TimeIdCursorKey) }.isInstanceOf(InvalidCursorException::class.java)
    }

    @Test
    @DisplayName("버전·필드·값 모양이 다르거나 정렬 위치가 바뀌어 다시 쓴 모양과 다르면 INVALID_CURSOR다")
    fun rejectsTamperedEnvelopes() {
        val at = position.at
        val id = position.id
        listOf(
            valid().replace("\"v\":1", "\"v\":2"),
            valid().replace("\"v\":1", "\"v\":1.0"),
            valid().replace("\"v\":1", "\"v\":\"1\""),
            valid(extra = ""","x":1"""),
            valid().replace(""","p":"$viewer"""", ""),
            valid().replace("\"c\":{\"email\":\"a@example.com\"}", "\"c\":{\"email\":1}"),
            valid(key = """{"at":"$at"}"""),
            valid(key = """{"at":"$at","id":"$id","x":"y"}"""),
            valid(key = """{"at":1,"id":"$id"}"""),
            valid(key = """{"at":"not-a-time","id":"$id"}"""),
            valid(key = """{"at":"$at","id":"${id.toString().uppercase()}"}"""),
            valid(key = """{"at":"+10000-01-01T00:00:00Z","id":"$id"}"""),
            valid() + "{}",
            """{"v":1,"v":1,"r":"admins","c":{"email":"a@example.com"},"p":"$viewer","k":{"at":"$at","id":"$id"}}""",
        ).forEach { json ->
            assertThatThrownBy { codec.decode(raw(json), scope, TimeIdCursorKey) }
                .`as`(json)
                .isInstanceOf(InvalidCursorException::class.java)
        }
    }

    // #57에서 코덱 세 벌을 하나로 합쳤다. 이미 발급한 커서가 계속 읽히고 같은 위치의 커서 문자열도 그대로인지 본다.
    @Test
    @DisplayName("정렬 위치마다 합치기 전 코덱과 같은 JSON을 만든다")
    fun keepsPreviousFormat() {
        fun json(cursor: String) = String(Base64.getUrlDecoder().decode(cursor))
        val kindPosition = TimeKindIdPosition(position.at, "POST", position.id)
        val kindScope = CursorScope("report-targets", mapOf("restricted" to "false"), viewer)

        assertThat(json(codec.encode(scope, TimeIdCursorKey, position)))
            .isEqualTo(
                """{"v":1,"r":"admins","c":{"email":"a@example.com"},"p":"$viewer","k":{"at":"${position.at}","id":"${position.id}"}}""",
            )
        assertThat(json(codec.encode(kindScope, TimeKindIdCursorKey(setOf("POST")), kindPosition)))
            .isEqualTo(
                """{"v":1,"r":"report-targets","c":{"restricted":"false"},"p":"$viewer",""" +
                    """"k":{"at":"${position.at}","kind":"POST","id":"${position.id}"}}""",
            )
    }
}
