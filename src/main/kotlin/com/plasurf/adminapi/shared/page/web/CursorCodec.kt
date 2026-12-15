package com.plasurf.adminapi.shared.page.web

import com.plasurf.adminapi.shared.page.CursorKey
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
 * 목록 API의 불투명 커서를 만들고 읽는다. 커서는 API 개념이라 inbound web 어댑터에서만 쓰고, 유스케이스에는 위치만 넘긴다.
 * 근거: plasurf-docs design/api/README.md "페이지 조회", design/api/openapi/common.yaml Cursor, InvalidPage
 *
 * plasurf-api `CursorCodec`과 같은 형식이다. 커서 = base64url로 감싼 JSON `{ v: 형식 버전, r: 경로, c: 조회 조건, p: 접근 주체,
 * k: 마지막 항목의 정렬 위치 }`. 발급은 패딩 없는 base64url이다. `k`는 값이 모두 문자열인 객체이고, 정렬 위치와 `k` 사이의
 * 변환은 목록마다 [CursorKey]가 맡는다. 봉투를 만들고 검사하는 코드는 여기 하나뿐이다(#57).
 *
 * 서명하지 않는다. 커서를 조작해도 자기 권한 밖을 읽을 수 없다. 서버가 페이지마다 권한을 다시 적용하고, 접근 주체를 현재 관리자와
 * 대조해 다른 사람의 커서는 `400`이며, 정렬 위치를 바꿔 봐야 같은 목록의 다른 자리로 건너뛸 뿐이다. 서명을 버리면서 키 관리 부담도
 * 없앴다. 정렬 위치에 남에게 보이면 안 되는 값을 넣는 목록이 생기면 이 판단을 다시 한다.
 *
 * 서버가 만든 모양이 아니면 잘못된 커서다. 앱의 JsonMapper 빈 대신 엄격한 전용 매퍼를 쓴다(모르는 필드, 중복 필드, 남는 토큰, 값의
 * 자동 변환을 모두 거절). 정렬 위치는 읽은 값을 다시 [CursorKey.fieldsOf]로 만들어 원래 값과 같은지 본다.
 *
 * 주의: 커서 원문은 로그와 예외 메시지에 넣지 않는다. 조회 조건(이메일 등)이 들어 있다. 그래서 파싱 예외도 원인으로 잇지 않는다.
 */
@Component
class CursorCodec {
    fun <P> encode(
        scope: CursorScope,
        key: CursorKey<P>,
        position: P,
    ): String {
        val envelope =
            MAPPER.createObjectNode().apply {
                put("v", VERSION)
                put("r", scope.route)
                putObject("c").apply { scope.conditions.toSortedMap().forEach { (name, value) -> put(name, value) } }
                put("p", scope.viewer)
                putObject("k").apply { key.fieldsOf(position).forEach { (name, value) -> put(name, value) } }
            }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(MAPPER.writeValueAsBytes(envelope))
    }

    /**
     * @param cursor 쿼리의 `cursor` 원문. 없으면 첫 페이지라 `null`
     * @throws InvalidCursorException 형식이 잘못됐거나 다른 경로·조회 조건·접근 주체·정렬 위치에 발급된 커서
     */
    fun <P> decode(
        cursor: String?,
        scope: CursorScope,
        key: CursorKey<P>,
    ): P? {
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
        val fields = stringFieldsOf(envelope["k"])?.takeIf { it.keys == key.fields } ?: throw InvalidCursorException()
        val position = key.positionOf(fields) ?: throw InvalidCursorException()
        if (key.fieldsOf(position) != fields) throw InvalidCursorException()
        return position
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
