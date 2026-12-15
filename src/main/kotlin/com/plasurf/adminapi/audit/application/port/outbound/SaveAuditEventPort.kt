package com.plasurf.adminapi.audit.application.port.outbound

import com.plasurf.adminapi.audit.application.port.inbound.RecordAuditEventCommand
import java.util.UUID

interface SaveAuditEventPort {
    /** 전송 대기 이벤트로 저장한다. 호출한 유스케이스의 트랜잭션 안에서 돈다. */
    suspend fun save(
        eventId: UUID,
        event: RecordAuditEventCommand,
    )
}
