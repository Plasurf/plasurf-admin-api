package com.plasurf.adminapi.auth.adapter.outbound.persistence

import com.plasurf.adminapi.auth.application.port.outbound.AdminSessionPort
import com.plasurf.adminapi.auth.domain.AdminSession
import com.plasurf.adminapi.shared.time.toUtcOffset
import kotlinx.coroutines.flow.firstOrNull
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.r2dbc.insert
import org.jetbrains.exposed.v1.r2dbc.selectAll
import org.jetbrains.exposed.v1.r2dbc.update
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.UUID

/** `admin_sessions` 읽기·갱신. 호출하는 유스케이스가 연 트랜잭션 안에서 돈다. */
@Component
class AdminSessionPersistenceAdapter : AdminSessionPort {
    override suspend fun create(
        session: AdminSession,
        tokenHash: ByteArray,
    ) {
        AdminSessionsTable.insert {
            it[id] = session.id
            it[adminAccountId] = session.adminId
            it[sessionTokenHash] = tokenHash
            it[createdAt] = session.lastSeenAt.toUtcOffset()
            it[lastSeenAt] = session.lastSeenAt.toUtcOffset()
            it[idleExpiresAt] = session.idleExpiresAt.toUtcOffset()
            it[expiresAt] = session.expiresAt.toUtcOffset()
        }
    }

    override suspend fun loadByTokenHash(tokenHash: ByteArray): AdminSession? =
        AdminSessionsTable
            .selectAll()
            .where { AdminSessionsTable.sessionTokenHash eq tokenHash }
            .firstOrNull()
            ?.toAdminSession()

    // 조건을 UPDATE의 WHERE에 다시 넣어, 읽은 뒤 끼어든 로그아웃을 되살리지 않는다.
    override suspend fun touch(
        session: AdminSession,
        now: Instant,
    ): Boolean {
        val at = now.toUtcOffset()
        val updated =
            AdminSessionsTable.update({
                (AdminSessionsTable.id eq session.id) and
                    AdminSessionsTable.revokedAt.isNull() and
                    (AdminSessionsTable.idleExpiresAt greater at) and
                    (AdminSessionsTable.expiresAt greater at)
            }) {
                it[lastSeenAt] = session.lastSeenAt.toUtcOffset()
                it[idleExpiresAt] = session.idleExpiresAt.toUtcOffset()
            }
        return updated > 0
    }

    override suspend fun revoke(
        sessionId: UUID,
        now: Instant,
    ) {
        AdminSessionsTable.update({ (AdminSessionsTable.id eq sessionId) and AdminSessionsTable.revokedAt.isNull() }) {
            it[revokedAt] = now.toUtcOffset()
        }
    }

    private fun ResultRow.toAdminSession() =
        AdminSession(
            id = this[AdminSessionsTable.id],
            adminId = this[AdminSessionsTable.adminAccountId],
            lastSeenAt = this[AdminSessionsTable.lastSeenAt].toInstant(),
            idleExpiresAt = this[AdminSessionsTable.idleExpiresAt].toInstant(),
            expiresAt = this[AdminSessionsTable.expiresAt].toInstant(),
            revokedAt = this[AdminSessionsTable.revokedAt]?.toInstant(),
        )
}
