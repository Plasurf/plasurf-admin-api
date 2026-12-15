package com.plasurf.adminapi.shared.page

import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.UUID

/**
 * 정렬 위치와 커서의 `k`(값이 모두 문자열인 객체) 사이의 변환 규칙. 커서 봉투는 `shared/page/web/CursorCodec` 하나가 처리하고,
 * 목록마다 다른 것은 이 규칙뿐이다. 정렬 위치가 도메인 타입이면 규칙도 그 도메인의 inbound web 어댑터에 둔다.
 *
 * - [fieldsOf]가 돌려준 순서대로 `k`에 쓴다. 순서를 바꾸면 같은 위치의 커서 문자열이 달라진다(읽기에는 영향 없음).
 * - [positionOf]는 읽을 수 없는 값이면 `null`이고, 코덱이 `400 INVALID_CURSOR`로 바꾼다. 코덱이 읽은 위치를 다시 [fieldsOf]로
 *   만들어 원래 값과 같은지 보므로, 같은 위치를 다르게 쓴 값(대문자 UUID, `+1`, `01`)은 규칙마다 막지 않아도 된다.
 */
interface CursorKey<P> {
    /** `k`에 있어야 하는 필드 이름. 정확히 이 필드만 있어야 한다. */
    val fields: Set<String>

    fun fieldsOf(position: P): Map<String, String>

    fun positionOf(fields: Map<String, String>): P?
}

/** [TimeIdPosition]의 커서 규칙. `k = { at, id }` */
object TimeIdCursorKey : CursorKey<TimeIdPosition> {
    override val fields = setOf("at", "id")

    override fun fieldsOf(position: TimeIdPosition) = mapOf("at" to position.at.toString(), "id" to position.id.toString())

    override fun positionOf(fields: Map<String, String>): TimeIdPosition? {
        val at = cursorInstantOf(fields.getValue("at")) ?: return null
        val id = cursorUuidOf(fields.getValue("id")) ?: return null
        return TimeIdPosition(at, id)
    }
}

/**
 * [TimeKindIdPosition]의 커서 규칙. `k = { at, kind, id }`
 *
 * @param kinds 이 목록이 쓰는 종류 값. 그 밖의 값은 잘못된 커서다
 */
class TimeKindIdCursorKey(
    private val kinds: Set<String>,
) : CursorKey<TimeKindIdPosition> {
    override val fields = setOf("at", "kind", "id")

    override fun fieldsOf(position: TimeKindIdPosition) =
        mapOf("at" to position.at.toString(), "kind" to position.kind, "id" to position.id.toString())

    override fun positionOf(fields: Map<String, String>): TimeKindIdPosition? {
        val at = cursorInstantOf(fields.getValue("at")) ?: return null
        val kind = fields.getValue("kind").takeIf { it in kinds } ?: return null
        val id = cursorUuidOf(fields.getValue("id")) ?: return null
        return TimeKindIdPosition(at, kind, id)
    }
}

// 시각은 앱 Clock으로 기록한 값이라 이 범위를 벗어나지 않는다. 밖의 값은 DB로 넘길 수 없어 500이 되므로 커서 오류로 막는다.
private val MIN_CURSOR_TIME: Instant = Instant.parse("0001-01-01T00:00:00Z")
private val MAX_CURSOR_TIME: Instant = Instant.parse("9999-12-31T23:59:59.999999999Z")

private fun cursorInstantOf(raw: String): Instant? =
    try {
        Instant.parse(raw).takeIf { it in MIN_CURSOR_TIME..MAX_CURSOR_TIME }
    } catch (_: DateTimeParseException) {
        null
    }

private fun cursorUuidOf(raw: String): UUID? =
    try {
        UUID.fromString(raw)
    } catch (_: IllegalArgumentException) {
        null
    }
