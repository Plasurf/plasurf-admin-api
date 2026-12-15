package com.plasurf.adminapi.audit.application.port.inbound

import java.time.Instant
import java.util.UUID

/**
 * 보안 감사 이벤트 기록. 다른 도메인의 유스케이스가 업무 변경과 같은 트랜잭션 안에서 부른다.
 * 업무 변경이 롤백되면 이벤트도 남지 않는다.
 * 근거: plasurf-docs policies/product-policy.md "감사 기록", design/data-lifecycle.md "감사 이벤트 전송", REVIEW.md R-05
 *
 * - 실제로 상태가 바뀐 경우에만 부른다. 업무 변경 하나에 이벤트 하나다.
 * - 이메일·비밀번호·토큰·쿠키·IP·신고 증빙 원문·조치 근거 원문은 담지 않는다. 종류마다 [AuditDetails] 타입을 따로 둬서 그런 값이
 *   들어갈 자리를 만들지 않았다. 사람과 원문은 ID로만 가리킨다.
 */
interface RecordAuditEventUseCase {
    /** @return 새로 발급한 이벤트 ID. 재전송에도 바뀌지 않는다. */
    suspend fun record(command: RecordAuditEventCommand): UUID
}

/**
 * @property occurredAt 업무 변경이 일어난 시각. 같은 트랜잭션에서 쓴 업무 행의 시각(예: `granted_at`)과 같은 값을 넘긴다.
 */
data class RecordAuditEventCommand(
    val occurredAt: Instant,
    val actor: AuditActor,
    val target: AuditTarget,
    val details: AuditDetails,
) {
    val type: AuditEventType get() = details.type
}
