package com.plasurf.adminapi.support

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.withTimeout
import org.jetbrains.exposed.v1.core.statements.StatementType
import org.jetbrains.exposed.v1.r2dbc.transactions.TransactionManager

/**
 * [requests]가 모두 지금 트랜잭션이 쥔 잠금 때문에 실제로 막힐 때까지 기다린다. 잠금을 쥔 트랜잭션 안에서 부른다.
 * 정해진 시간만 기다리면 느린 환경에서 요청이 잠금에 닿기 전에 다음 단계로 넘어가, 확인하려던 경합 없이 통과할 수 있다.
 *
 * 같은 행을 둘 이상이 기다리면 뒤의 요청은 앞의 요청에 막히므로, 이어서 막힌 연결까지 센다.
 * `pg_stat_activity`는 트랜잭션 안에서 처음 읽은 내용이 고정되므로 `pg_locks`를 본다.
 */
suspend fun awaitBlockedByThisTransaction(vararg requests: Deferred<*>) {
    withTimeout(10_000) {
        while (connectionsBlockedByThisTransaction() < requests.size) {
            check(requests.none { it.isCompleted }) { "요청이 잠금을 기다리지 않고 끝났다" }
            delay(20)
        }
    }
}

private suspend fun connectionsBlockedByThisTransaction(): Long =
    checkNotNull(
        TransactionManager.current().exec(
            """
            WITH RECURSIVE blocked(pid) AS (
                SELECT pid FROM pg_locks WHERE NOT granted AND pg_backend_pid() = ANY (pg_blocking_pids(pid))
                UNION
                SELECT l.pid FROM pg_locks l JOIN blocked b ON b.pid = ANY (pg_blocking_pids(l.pid)) WHERE NOT l.granted
            )
            SELECT count(*) FROM blocked
            """.trimIndent(),
            explicitStatementType = StatementType.SELECT,
        ) { it.get(0) as Long },
    ).single() ?: 0
