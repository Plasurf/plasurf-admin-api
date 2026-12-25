package com.plasurf.adminapi.support

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.withTimeout
import org.jetbrains.exposed.v1.core.statements.StatementType
import org.jetbrains.exposed.v1.r2dbc.transactions.TransactionManager

/**
 * 지금 트랜잭션이 쥔 잠금에 다른 연결이 실제로 막힐 때까지 기다린다. 잠금을 쥔 트랜잭션 안에서 부른다.
 * 정해진 시간만 기다리면 느린 환경에서 [request]가 잠금에 닿기 전에 다음 단계로 넘어가, 확인하려던 경합 없이 통과할 수 있다.
 *
 * `pg_stat_activity`는 트랜잭션 안에서 처음 읽은 내용이 고정되므로 `pg_locks`를 본다.
 */
suspend fun awaitBlockedByThisTransaction(request: Deferred<*>) {
    withTimeout(10_000) {
        while (!someoneIsBlockedByThisTransaction()) {
            check(!request.isCompleted) { "요청이 잠금을 기다리지 않고 끝났다" }
            delay(20)
        }
    }
}

private suspend fun someoneIsBlockedByThisTransaction(): Boolean =
    checkNotNull(
        TransactionManager.current().exec(
            "SELECT EXISTS (SELECT 1 FROM pg_locks WHERE NOT granted AND pg_backend_pid() = ANY (pg_blocking_pids(pid)))",
            explicitStatementType = StatementType.SELECT,
        ) { it.get(0) as Boolean },
    ).single() == true
