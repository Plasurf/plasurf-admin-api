package com.plasurf.adminapi.shared.page.web

import com.plasurf.adminapi.shared.page.CursorScope
import com.plasurf.adminapi.shared.page.InvalidCursorException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.Base64
import java.util.UUID

// plasurf-docs design/api/README.md "페이지 조회": 다른 경로·조회 조건·접근 주체에 발급된 커서와 잘못된 커서는 400 INVALID_CURSOR
class SortKeyCursorCodecTest {
    private val codec = SortKeyCursorCodec()
    private val viewer = UUID.randomUUID().toString()
    private val scope = CursorScope("place-categories", emptyMap(), viewer)
    private val fields = setOf("sortOrder", "code")
    private val key = mapOf("sortOrder" to "-3", "code" to "cafe")

    private fun raw(json: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray())

    private fun valid(
        k: String = """{"code":"cafe","sortOrder":"-3"}""",
        extra: String = "",
    ) = """{"v":1,"r":"place-categories","c":{},"p":"$viewer","k":$k$extra}"""

    private fun assertInvalid(
        cursor: String,
        decodeScope: CursorScope = scope,
        keyFields: Set<String> = fields,
    ) {
        assertThatThrownBy { codec.decode(cursor, decodeScope, keyFields) }.`as`(cursor).isInstanceOf(InvalidCursorException::class.java)
    }

    @Test
    @DisplayName("만든 커서를 같은 범위로 읽으면 같은 위치이고, 커서가 없으면 첫 페이지이며, 서버가 만든 모양은 필드 순서와 관계없이 받는다")
    fun roundTrips() {
        val cursor = codec.encode(scope, key)

        assertThat(cursor).doesNotContain("=").doesNotContain("+").doesNotContain("/")
        assertThat(codec.decode(cursor, scope, fields)).isEqualTo(key)
        assertThat(codec.decode(null, scope, fields)).isNull()
        assertThat(codec.decode(raw(valid()), scope, fields)).isEqualTo(key)
    }

    @Test
    @DisplayName("다른 경로, 다른 조회 조건, 다른 접근 주체, 다른 정렬 키로 읽으면 INVALID_CURSOR다")
    fun rejectsOtherScopes() {
        val cursor = codec.encode(scope, key)

        listOf(
            scope.copy(route = "place-labels"),
            scope.copy(conditions = mapOf("q" to "x")),
            scope.copy(viewer = UUID.randomUUID().toString()),
        ).forEach { assertInvalid(cursor, decodeScope = it) }
        assertInvalid(cursor, keyFields = setOf("code"))
        assertInvalid(codec.encode(scope.copy(conditions = mapOf("q" to "x")), key))
    }

    @Test
    @DisplayName("서버가 만든 모양이 아니면(필드 누락·추가·중복, 타입 변경, 버전 다름, base64·JSON 아님) INVALID_CURSOR다")
    fun rejectsMalformedCursors() {
        listOf(
            "garbage!",
            raw("not json"),
            raw("[]"),
            raw(valid(extra = ""","x":1""")),
            raw(valid(extra = ""","k":{}""")),
            raw(valid().replace("\"v\":1", "\"v\":2")),
            raw(valid().replace("\"v\":1", "\"v\":\"1\"")),
            raw(valid().replace("\"c\":{}", "\"c\":[]")),
            raw(valid(k = """{"code":"cafe","sortOrder":-3}""")),
            raw(valid(k = """{"code":"cafe"}""")),
            raw(valid(k = """{"code":"cafe","sortOrder":"-3","x":"y"}""")),
            raw(valid(k = "\"cafe\"")),
            raw(valid() + " {}"),
        ).forEach { assertInvalid(it) }
    }
}
