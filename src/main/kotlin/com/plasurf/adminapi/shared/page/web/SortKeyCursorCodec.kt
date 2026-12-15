package com.plasurf.adminapi.shared.page.web

import com.plasurf.adminapi.shared.page.CursorScope
import com.plasurf.adminapi.shared.page.InvalidCursorException
import org.springframework.stereotype.Component
import tools.jackson.core.JacksonException
import tools.jackson.core.StreamReadFeature
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.JsonNode
import tools.jackson.databind.cfg.CoercionAction
import tools.jackson.databind.cfg.CoercionInputShape
import tools.jackson.databind.json.JsonMapper
import java.util.Base64

/**
 * 정렬 위치가 시각·ID가 아닌 목록(예: 카테고리의 `sortOrder`·`code`)의 불투명 커서를 만들고 읽는다.
 * 근거: plasurf-docs design/api/README.md "페이지 조회", design/api/openapi/common.yaml Cursor, InvalidPage
 *
 * 봉투는 [CursorCodec]과 같은 base64url JSON `{ v, r, c, p, k }`이고, `k`만 문자열 필드의 객체다. 정렬 키마다 값 타입이 달라
 * 위치를 문자열 맵으로 주고받고, 맵과 위치 타입 사이의 변환과 검증(숫자 형식, 코드 형식)은 목록을 가진 도메인의 inbound web
 * 어댑터가 한다. [CursorCodec]은 `TimeIdPosition` 전용이라 고치지 않고 이 파일을 따로 더했다. 두 코덱을 하나로 합치는 일은
 * 여러 도메인이 쓰는 `shared` 변경이라 별도 PR로 한다.
 *
 * 서명하지 않는 이유, 엄격한 전용 매퍼를 쓰는 이유, 커서 원문을 로그·예외에 넣지 않는 이유는 [CursorCodec]과 같다.
 */
@Component
class SortKeyCursorCodec {
    fun encode(
        scope: CursorScope,
        key: Map<String, String>,
    ): String {
        val envelope =
            MAPPER.createObjectNode().apply {
                put("v", VERSION)
                put("r", scope.route)
                putObject("c").apply { scope.conditions.toSortedMap().forEach { (name, value) -> put(name, value) } }
                put("p", scope.viewer)
                putObject("k").apply { key.toSortedMap().forEach { (name, value) -> put(name, value) } }
            }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(MAPPER.writeValueAsBytes(envelope))
    }

    /**
     * @param cursor 쿼리의 `cursor` 원문. 없으면 첫 페이지라 `null`
     * @param keyFields 정렬 위치의 필드 이름. 커서의 `k`가 정확히 이 필드들의 문자열 값이어야 한다
     * @return 정렬 위치의 필드 값. 값의 형식은 호출한 쪽이 검사하고, 틀리면 [InvalidCursorException]을 던진다
     * @throws InvalidCursorException 형식이 잘못됐거나 다른 경로·조회 조건·접근 주체에 발급된 커서
     */
    fun decode(
        cursor: String?,
        scope: CursorScope,
        keyFields: Set<String>,
    ): Map<String, String>? {
        if (cursor == null) return null
        val envelope = readEnvelope(cursor)
        if (envelope.propertyNames().asSequence().toSet() != ENVELOPE_FIELDS) throw InvalidCursorException()
        val version = envelope["v"]
        val route = envelope["r"]
        val viewer = envelope["p"]
        val issuedFor =
            version.isInt &&
                version.intValue() == VERSION &&
                route.isString &&
                route.stringValue() == scope.route &&
                stringFieldsOf(envelope["c"]) == scope.conditions &&
                viewer.isString &&
                viewer.stringValue() == scope.viewer
        if (!issuedFor) throw InvalidCursorException()
        return stringFieldsOf(envelope["k"])?.takeIf { it.keys == keyFields } ?: throw InvalidCursorException()
    }

    private fun readEnvelope(cursor: String): JsonNode =
        try {
            MAPPER.readTree(Base64.getUrlDecoder().decode(cursor)).takeIf { it.isObject } ?: throw InvalidCursorException()
        } catch (_: IllegalArgumentException) {
            throw InvalidCursorException()
        } catch (_: JacksonException) {
            throw InvalidCursorException()
        }

    /** 값이 모두 문자열인 객체면 그 맵, 아니면 `null`. */
    private fun stringFieldsOf(node: JsonNode): Map<String, String>? {
        if (!node.isObject) return null
        return node
            .propertyNames()
            .asSequence()
            .associateWith { name -> node[name].takeIf { it.isString }?.stringValue() ?: return null }
    }

    private companion object {
        /** 커서 형식을 바꾸면 올린다. 옛 커서는 `400 INVALID_CURSOR`가 되고 웹은 첫 페이지부터 다시 읽는다. */
        const val VERSION = 1
        val ENVELOPE_FIELDS = setOf("v", "r", "c", "p", "k")

        val MAPPER: JsonMapper =
            JsonMapper
                .builder()
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                .withCoercionConfigDefaults { config ->
                    listOf(CoercionInputShape.Integer, CoercionInputShape.Float, CoercionInputShape.Boolean, CoercionInputShape.String)
                        .forEach { shape -> config.setCoercion(shape, CoercionAction.Fail) }
                }.build()
    }
}
