package com.plasurf.adminapi.shared.adapter.outbound.persistence

import com.plasurf.adminapi.shared.application.port.outbound.TransactionPort
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.jetbrains.exposed.v1.r2dbc.transactions.suspendTransaction
import org.springframework.stereotype.Component

/**
 * [TransactionPort]를 Exposed R2DBC `suspendTransaction`으로 구현한다.
 *
 * 각 도메인의 persistence 어댑터는 이 트랜잭션 안에서 Exposed DSL을 쓴다. Spring의 트랜잭션 관리(`@Transactional`)와
 * 섞으면 경계가 두 곳에 생겨 Exposed 쪽 하나로만 관리한다. 격리 수준은 PostgreSQL 기본값(READ COMMITTED)을 쓰고,
 * 필요한 흐름은 어댑터에서 `SELECT ... FOR UPDATE`로 행을 잠근다.
 */
@Component
class ExposedTransactionAdapter(
    private val database: R2dbcDatabase,
) : TransactionPort {
    override suspend fun <T> inTransaction(block: suspend () -> T): T = suspendTransaction(db = database) { block() }
}
