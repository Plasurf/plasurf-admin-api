package com.plasurf.adminapi.shared.adapter.outbound.persistence

import com.plasurf.adminapi.shared.application.port.outbound.TransactionPort
import io.r2dbc.spi.IsolationLevel
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.jetbrains.exposed.v1.r2dbc.transactions.suspendTransaction
import org.springframework.stereotype.Component

/**
 * [TransactionPort]를 Exposed R2DBC `suspendTransaction`으로 구현한다.
 *
 * 각 도메인의 persistence 어댑터는 이 트랜잭션 안에서 Exposed DSL을 쓴다. Spring의 트랜잭션 관리(`@Transactional`)와
 * 섞으면 경계가 두 곳에 생겨 Exposed 쪽 하나로만 관리한다.
 *
 * 격리 수준은 READ COMMITTED로 명시한다. PostgreSQL 기본값과 같지만 서버·데이터베이스 설정이 바뀌어도 같은 보장을 받으려고
 * 기본값에 기대지 않았다. 동시에 같은 행을 바꾸는 흐름은 어댑터에서 `SELECT ... FOR UPDATE`로 잠근다 (REVIEW.md R-05).
 */
@Component
class ExposedTransactionAdapter(
    private val database: R2dbcDatabase,
) : TransactionPort {
    override suspend fun <T> inTransaction(block: suspend () -> T): T =
        suspendTransaction(db = database, transactionIsolation = IsolationLevel.READ_COMMITTED) { block() }
}
