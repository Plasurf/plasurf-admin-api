package com.plasurf.adminapi.auth.adapter.outbound.persistence

import com.plasurf.adminapi.auth.application.port.outbound.PasswordResetRequestLogPort
import com.plasurf.adminapi.auth.domain.PasswordResetRequestLimits
import com.plasurf.adminapi.auth.domain.PasswordResetRequestScope
import com.plasurf.adminapi.shared.time.toUtcOffset
import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.r2dbc.insert
import org.jetbrains.exposed.v1.r2dbc.select
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.UUID

/**
 * `password_reset_requests`의 `ADMIN` 행. 근거: plasurf-docs design/data-model.md `password_reset_requests`
 *
 * 관리자 백엔드는 자기 영역의 조회·삽입 권한만 있다. 만료 행은 worker가 지운다 (infrastructure/postgresql.md "접근과 권한").
 */
@Component
class PasswordResetRequestPersistenceAdapter : PasswordResetRequestLogPort {
    override suspend fun lock(
        scope: PasswordResetRequestScope,
        key: ByteArray,
    ) = acquireAdvisoryLock("password_reset_requests:$REALM:${scope.name}", key)

    // expires_at = requested_at + 60분(CHECK)이라 `expires_at > now`와 같은 조건이다. requested_at으로 써야 집계 인덱스를 탄다.
    override suspend fun countedAt(
        scope: PasswordResetRequestScope,
        key: ByteArray,
        now: Instant,
    ): List<Instant> =
        PasswordResetRequestsTable
            .select(PasswordResetRequestsTable.requestedAt)
            .where {
                (PasswordResetRequestsTable.realm eq REALM) and
                    (PasswordResetRequestsTable.scopeType eq scope.name) and
                    (PasswordResetRequestsTable.scopeKey eq key) and
                    (PasswordResetRequestsTable.requestedAt greater now.minus(PasswordResetRequestLimits.WINDOW).toUtcOffset())
            }.toList()
            .map { it[PasswordResetRequestsTable.requestedAt].toInstant() }

    override suspend fun record(
        scope: PasswordResetRequestScope,
        key: ByteArray,
        now: Instant,
    ) {
        PasswordResetRequestsTable.insert {
            it[id] = UUID.randomUUID()
            it[realm] = REALM
            it[scopeType] = scope.name
            it[scopeKey] = key
            it[requestedAt] = now.toUtcOffset()
            it[expiresAt] = now.plus(PasswordResetRequestLimits.WINDOW).toUtcOffset()
        }
    }

    private companion object {
        const val REALM = "ADMIN"
    }
}
