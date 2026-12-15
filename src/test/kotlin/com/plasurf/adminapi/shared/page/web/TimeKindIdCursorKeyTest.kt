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
class TimeKindIdCursorKeyTest {
    private val codec = CursorCodec()
    private val viewer = UUID.randomUUID().toString()
    private val scope = CursorScope("report-targets", mapOf("restricted" to "false"), viewer)
    private val key = TimeKindIdCursorKey(setOf("POST", "PROFILE"))
    private val position = TimeKindIdPosition(Instant.parse("2026-12-15T05:00:00.123456Z"), "POST", UUID.randomUUID())

    private fun raw(json: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray())

    private fun withKey(key: String) = raw("""{"v":1,"r":"report-targets","c":{"restricted":"false"},"p":"$viewer","k":$key}""")

    @Test
    @DisplayName("만든 커서를 같은 범위로 읽으면 같은 위치가 되고, 커서가 없으면 첫 페이지다")
    fun roundTrips() {
        val cursor = codec.encode(scope, key, position)

        assertThat(cursor).doesNotContain("=").doesNotContain("+").doesNotContain("/")
        assertThat(codec.decode(cursor, scope, key)).isEqualTo(position)
        assertThat(codec.decode(null, scope, key)).isNull()
    }

    @Test
    @DisplayName("다른 경로, 다른 조회 조건, 다른 접근 주체로 읽으면 INVALID_CURSOR다")
    fun rejectsOtherScopes() {
        val cursor = codec.encode(scope, key, position)

        listOf(
            scope.copy(route = "reports"),
            scope.copy(conditions = emptyMap()),
            scope.copy(conditions = mapOf("restricted" to "true")),
            scope.copy(viewer = UUID.randomUUID().toString()),
        ).forEach { other ->
            assertThatThrownBy { codec.decode(cursor, other, key) }.isInstanceOf(InvalidCursorException::class.java)
        }
    }

    @Test
    @DisplayName("목록이 쓰지 않는 종류 값과 시각·ID 정렬 위치의 커서는 INVALID_CURSOR다")
    fun rejectsOtherKeys() {
        val timeIdCursor = codec.encode(scope, TimeIdCursorKey, TimeIdPosition(position.at, position.id))

        assertThatThrownBy {
            codec.decode(
                codec.encode(scope, TimeKindIdCursorKey(setOf("REVIEW")), position.copy(kind = "REVIEW")),
                scope,
                key,
            )
        }.isInstanceOf(InvalidCursorException::class.java)
        assertThatThrownBy { codec.decode(timeIdCursor, scope, key) }.isInstanceOf(InvalidCursorException::class.java)
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("서버가 만든 모양이 아닌 정렬 위치는 INVALID_CURSOR다")
    @ValueSource(
        strings = [
            """{"at":"2026-12-15T05:00:00Z","kind":"POST"}""",
            """{"at":"2026-12-15T05:00:00Z","kind":"POST","id":"x"}""",
            """{"at":"2026-12-15T05:00:00Z","kind":1,"id":"00000000-0000-0000-0000-000000000001"}""",
            """{"at":"yesterday","kind":"POST","id":"00000000-0000-0000-0000-000000000001"}""",
            """{"at":"2026-12-15T05:00:00Z","kind":"POST","id":"00000000-0000-0000-0000-000000000001","x":1}""",
            """{"at":"2026-12-15T05:00:00Z","kind":"POST","id":"1-1-1-1-1"}""",
        ],
    )
    fun rejectsMalformedKey(k: String) {
        assertThatThrownBy { codec.decode(withKey(k), scope, key) }.isInstanceOf(InvalidCursorException::class.java)
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("base64url JSON 객체가 아니면 INVALID_CURSOR다")
    @ValueSource(strings = ["not-base64!!", "e30", "bnVsbA", "W10"])
    fun rejectsMalformedEncoding(cursor: String) {
        assertThatThrownBy { codec.decode(cursor, scope, key) }.isInstanceOf(InvalidCursorException::class.java)
    }
}
