package com.plasurf.adminapi.shared.page.web

import com.plasurf.adminapi.shared.page.CursorScope
import com.plasurf.adminapi.shared.page.InvalidCursorException
import com.plasurf.adminapi.shared.page.TimeKindIdPosition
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
 * 정렬 위치가 [TimeKindIdPosition]인 목록의 커서. 봉투 `{ v, r, c, p, k }`와 검사 규칙은 [CursorCodec]과 같고, 정렬 위치 `k`만
 * `{ at, kind, id }`다. 근거: plasurf-docs design/api/README.md "페이지 조회"
 *
 * [CursorCodec]은 [com.plasurf.adminapi.shared.page.TimeIdPosition] 전용이라 고치지 않고 새로 뒀다. 서명하지 않는 이유와 엄격한
 * 전용 매퍼를 쓰는 이유도 [CursorCodec]과 같다. 커서 원문은 로그와 예외 메시지에 넣지 않는다.
 */
@Component
class TimeKindIdCursorCodec {
    fun encode(
        scope: CursorScope,
        position: TimeKindIdPosition,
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
     * @param kinds 이 목록이 쓰는 종류 값. 그 밖의 값은 잘못된 커서다
     * @throws InvalidCursorException 형식이 잘못됐거나 다른 경로·조회 조건·접근 주체에 발급된 커서
     */
    fun decode(
        cursor: String?,
        scope: CursorScope,
        kinds: Set<String>,
    ): TimeKindIdPosition? {
        if (cursor == null) return null
        val envelope = readEnvelope(cursor)
        if (envelope.propertyNames().asSequence().toSet() != ENVELOPE_FIELDS) throw InvalidCursorException()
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
        if (position.kind !in kinds || keyOf(position) != key) throw InvalidCursorException()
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

    private fun keyOf(position: TimeKindIdPosition): ObjectNode =
        MAPPER.createObjectNode().apply {
            put("at", position.at.toString())
            put("kind", position.kind)
            put("id", position.id.toString())
        }

    // 시각 범위는 CursorCodec과 같다. 밖의 값은 DB로 넘길 수 없어 500이 되므로 커서 오류로 막는다.
    private fun positionOf(key: ObjectNode): TimeKindIdPosition {
        if (key.propertyNames().asSequence().toSet() != KEY_FIELDS) throw InvalidCursorException()
        val at = key["at"].takeIf { it.isString }?.stringValue() ?: throw InvalidCursorException()
        val kind = key["kind"].takeIf { it.isString }?.stringValue() ?: throw InvalidCursorException()
        val id = key["id"].takeIf { it.isString }?.stringValue() ?: throw InvalidCursorException()
        return try {
            TimeKindIdPosition(Instant.parse(at), kind, UUID.fromString(id))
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
        val KEY_FIELDS = setOf("at", "kind", "id")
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
