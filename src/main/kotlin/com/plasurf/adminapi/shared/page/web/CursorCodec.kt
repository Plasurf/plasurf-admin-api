package com.plasurf.adminapi.shared.page.web

import com.plasurf.adminapi.shared.page.CursorScope
import com.plasurf.adminapi.shared.page.InvalidCursorException
import com.plasurf.adminapi.shared.page.TimeIdPosition
import org.springframework.stereotype.Component
import tools.jackson.core.JacksonException
import tools.jackson.core.StreamReadFeature
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.JsonNode
import tools.jackson.databind.cfg.CoercionAction
import tools.jackson.databind.cfg.CoercionInputShape
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ObjectNode
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.Base64
import java.util.UUID

/**
 * 목록 API의 불투명 커서를 만들고 읽는다. 커서는 API 개념이라 inbound web 어댑터에서만 쓰고, 유스케이스에는 위치만 넘긴다.
 * 근거: plasurf-docs design/api/README.md "페이지 조회", design/api/openapi/common.yaml Cursor, InvalidPage
 *
 * plasurf-api `CursorCodec`과 같은 형식이다. 커서 = base64url로 감싼 JSON `{ v: 형식 버전, r: 경로, c: 조회 조건, p: 접근 주체,
 * k: 마지막 항목의 정렬 위치 }`. 발급은 패딩 없는 base64url이다.
 *
 * 서명하지 않는다. 커서를 조작해도 자기 권한 밖을 읽을 수 없다. 서버가 페이지마다 권한을 다시 적용하고, 접근 주체를 현재 관리자와
 * 대조해 다른 사람의 커서는 `400`이며, 정렬 위치를 바꿔 봐야 같은 목록의 다른 자리로 건너뛸 뿐이다. 서명을 버리면서 키 관리 부담도
 * 없앴다. 정렬 위치에 남에게 보이면 안 되는 값을 넣는 목록이 생기면 이 판단을 다시 한다.
 *
 * 서버가 만든 모양이 아니면 잘못된 커서다. 앱의 JsonMapper 빈 대신 엄격한 전용 매퍼를 쓴다(모르는 필드, 중복 필드, 남는 토큰, 값의
 * 자동 변환을 모두 거절). 정렬 위치는 읽은 값을 다시 JSON으로 만들어 원래 모양과 같은지 본다.
 *
 * 주의: 커서 원문은 로그와 예외 메시지에 넣지 않는다. 조회 조건(이메일 등)이 들어 있다. 그래서 파싱 예외도 원인으로 잇지 않는다.
 */
@Component
class CursorCodec {
    fun encode(
        scope: CursorScope,
        position: TimeIdPosition,
    ): String {
        val envelope =
            MAPPER.createObjectNode().apply {
                put("v", VERSION)
                put("r", scope.route)
                putObject("c").apply { scope.conditions.toSortedMap().forEach { (name, value) -> put(name, value) } }
                put("p", scope.viewer)
                set("k", keyOf(position))
            }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(MAPPER.writeValueAsBytes(envelope))
    }

    /**
     * @param cursor 쿼리의 `cursor` 원문. 없으면 첫 페이지라 `null`
     * @throws InvalidCursorException 형식이 잘못됐거나 다른 경로·조회 조건·접근 주체에 발급된 커서
     */
    fun decode(
        cursor: String?,
        scope: CursorScope,
    ): TimeIdPosition? {
        if (cursor == null) return null
        val envelope = readEnvelope(cursor)
        val fields = envelope.propertyNames().asSequence().toSet()
        if (fields != ENVELOPE_FIELDS) throw InvalidCursorException()
        val version = envelope["v"]
        val route = envelope["r"]
        val conditions = envelope["c"]
        val viewer = envelope["p"]
        val key = envelope["k"]
        val issuedFor =
            version.isInt &&
                version.intValue() == VERSION &&
                route.isString &&
                route.stringValue() == scope.route &&
                conditions.isObject &&
                conditionsOf(conditions) == scope.conditions &&
                viewer.isString &&
                viewer.stringValue() == scope.viewer &&
                key.isObject
        if (!issuedFor) throw InvalidCursorException()
        val position = positionOf(key as ObjectNode)
        if (keyOf(position) != key) throw InvalidCursorException()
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

    private fun conditionsOf(node: JsonNode): Map<String, String>? =
        node
            .propertyNames()
            .asSequence()
            .associateWith { name -> node[name].takeIf { it.isString }?.stringValue() ?: return null }

    private fun keyOf(position: TimeIdPosition): ObjectNode =
        MAPPER.createObjectNode().apply {
            put("at", position.at.toString())
            put("id", position.id.toString())
        }

    // 시각은 앱 Clock으로 기록한 값이라 이 범위를 벗어나지 않는다. 밖의 값은 DB로 넘길 수 없어 500이 되므로 커서 오류로 막는다.
    private fun positionOf(key: ObjectNode): TimeIdPosition {
        if (key.propertyNames().asSequence().toSet() != KEY_FIELDS) throw InvalidCursorException()
        val at = key["at"].takeIf { it.isString }?.stringValue() ?: throw InvalidCursorException()
        val id = key["id"].takeIf { it.isString }?.stringValue() ?: throw InvalidCursorException()
        return try {
            TimeIdPosition(Instant.parse(at), UUID.fromString(id))
                .takeIf { it.at in MIN_TIME..MAX_TIME }
                ?: throw InvalidCursorException()
        } catch (_: DateTimeParseException) {
            throw InvalidCursorException()
        } catch (_: IllegalArgumentException) {
            throw InvalidCursorException()
        }
    }

    private companion object {
        /** 커서 형식을 바꾸면 올린다. 옛 커서는 `400 INVALID_CURSOR`가 되고 웹은 첫 페이지부터 다시 읽는다. */
        const val VERSION = 1
        val ENVELOPE_FIELDS = setOf("v", "r", "c", "p", "k")
        val KEY_FIELDS = setOf("at", "id")
        val MIN_TIME: Instant = Instant.parse("0001-01-01T00:00:00Z")
        val MAX_TIME: Instant = Instant.parse("9999-12-31T23:59:59.999999999Z")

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
