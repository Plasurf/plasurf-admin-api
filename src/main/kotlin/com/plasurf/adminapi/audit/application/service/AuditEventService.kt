package com.plasurf.adminapi.audit.application.service

import com.plasurf.adminapi.audit.application.port.inbound.RecordAuditEventCommand
import com.plasurf.adminapi.audit.application.port.inbound.RecordAuditEventUseCase
import com.plasurf.adminapi.audit.application.port.outbound.SaveAuditEventPort
import com.plasurf.adminapi.shared.persistence.TransactionPort
import org.springframework.stereotype.Service
import java.util.UUID

/**
 * 감사 이벤트 기록. 트랜잭션 포트는 열린 트랜잭션 안에서 부르면 바깥에 합류하므로, 호출한 업무 변경과 함께 커밋·롤백된다.
 * 트랜잭션 밖에서 부르면 이 기록만으로 트랜잭션을 연다.
 */
@Service
class AuditEventService(
    private val events: SaveAuditEventPort,
    private val transactions: TransactionPort,
) : RecordAuditEventUseCase {
    override suspend fun record(command: RecordAuditEventCommand): UUID {
        val eventId = UUID.randomUUID()
        transactions.inTransaction { events.save(eventId, command) }
        return eventId
    }
}
