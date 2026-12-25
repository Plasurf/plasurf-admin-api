package com.plasurf.adminapi.audit.adapter.outbound.persistence

import com.plasurf.adminapi.audit.application.port.inbound.RecordAuditEventCommand
import com.plasurf.adminapi.audit.application.port.outbound.SaveAuditEventPort
import com.plasurf.adminapi.shared.time.toUtcOffset
import com.plasurf.adminapi.shared.web.RequestIdFilter
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.reactor.ReactorContext
import org.jetbrains.exposed.v1.core.TextColumnType
import org.jetbrains.exposed.v1.core.statements.StatementType
import org.jetbrains.exposed.v1.javatime.JavaOffsetDateTimeColumnType
import org.jetbrains.exposed.v1.r2dbc.transactions.TransactionManager
import org.springframework.stereotype.Component
import tools.jackson.databind.json.JsonMapper
import java.util.UUID

/**
 * `audit_outbox`에 감사 이벤트를 쓴다. 근거: plasurf-docs design/data-model.md `audit_outbox`, design/data-lifecycle.md "감사 이벤트 전송"
 *
 * payload는 같은 문서의 "감사 이벤트 공통 형식"이다. 값이 `null`이어도 키를 모두 넣는다.
 * `{ schemaVersion, source, actor: { type, id }, target: { type, id }, result, requestId, details }`.
 * 업무 변경과 같은 트랜잭션에서 쓰므로 롤백된 변경은 남지 않고 `result`는 늘 `SUCCEEDED`다.
 * `next_attempt_at`은 바로 보낼 수 있게 발생 시각으로 둔다. 나머지 전송 컬럼은 worker가 쓴다.
 */
@Component
class AuditOutboxPersistenceAdapter(
    private val jsonMapper: JsonMapper,
) : SaveAuditEventPort {
    override suspend fun save(
        eventId: UUID,
        event: RecordAuditEventCommand,
    ) {
        val occurredAt = event.occurredAt.toUtcOffset()
        TransactionManager.current().exec(
            INSERT,
            listOf(
                TextColumnType() to eventId.toString(),
                TextColumnType() to event.type.name,
                TextColumnType() to jsonMapper.writeValueAsString(payloadOf(event, requestId())),
                JavaOffsetDateTimeColumnType() to occurredAt,
                JavaOffsetDateTimeColumnType() to occurredAt,
            ),
            StatementType.INSERT,
        )
    }

    private fun payloadOf(
        event: RecordAuditEventCommand,
        requestId: String?,
    ): Map<String, Any?> =
        linkedMapOf(
            "schemaVersion" to SCHEMA_VERSION,
            "source" to SOURCE,
            "actor" to mapOf("type" to event.actor.type.name, "id" to event.actor.id?.toString()),
            "target" to mapOf("type" to event.target.type.name, "id" to event.target.id.toString()),
            "result" to RESULT,
            "requestId" to requestId,
            // 종류는 event_type 컬럼에 따로 있어 details에서는 뺀다.
            "details" to jsonMapper.convertValue(event.details, Map::class.java).filterKeys { it != "type" },
        )

    // 요청 ID 필터가 리액터 컨텍스트에 넣은 값. 요청 밖(작업, 테스트)에서 기록하면 null이다.
    private suspend fun requestId(): String? =
        currentCoroutineContext()[ReactorContext]
            ?.context
            ?.getOrDefault<String>(RequestIdFilter.REQUEST_ID_ATTRIBUTE, null)

    private companion object {
        const val SCHEMA_VERSION = 1
        const val SOURCE = "admin-api"
        const val RESULT = "SUCCEEDED"
        const val INSERT =
            "INSERT INTO audit_outbox (event_id, event_type, payload, occurred_at, next_attempt_at) " +
                "VALUES (CAST(? AS uuid), ?, CAST(? AS jsonb), ?, ?)"
    }
}
