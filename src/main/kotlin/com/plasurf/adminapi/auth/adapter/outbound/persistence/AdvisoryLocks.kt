package com.plasurf.adminapi.auth.adapter.outbound.persistence

import kotlinx.coroutines.flow.collect
import org.jetbrains.exposed.v1.core.LongColumnType
import org.jetbrains.exposed.v1.core.statements.StatementType
import org.jetbrains.exposed.v1.r2dbc.transactions.TransactionManager
import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * 집계 범위 하나를 트랜잭션이 끝날 때까지 잠근다. 잠글 행이 아직 없을 수 있어 행 잠금 대신 쓴다.
 * 잠금 키는 용도 이름과 집계 키의 SHA-256 앞 8바이트다. 겹쳐도 다른 키 둘이 서로 기다릴 뿐 결과는 틀리지 않는다.
 *
 * @param namespace 용도·인증 영역·범위. 예: `login_throttles:ADMIN:ACCOUNT`
 */
internal suspend fun acquireAdvisoryLock(
    namespace: String,
    scopeKey: ByteArray,
) {
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update("$namespace:".toByteArray(Charsets.UTF_8))
    val lockKey = ByteBuffer.wrap(digest.digest(scopeKey)).long
    TransactionManager
        .current()
        .exec("SELECT 1 FROM pg_advisory_xact_lock(?)", listOf(LongColumnType() to lockKey), StatementType.SELECT) { it.get(0) }
        ?.collect()
}
