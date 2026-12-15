package com.plasurf.adminapi.auth.application.service

import com.plasurf.adminapi.auth.application.port.inbound.AuthenticateAdminUseCase
import com.plasurf.adminapi.auth.application.port.inbound.SignOutAdminUseCase
import com.plasurf.adminapi.auth.application.port.outbound.AdminSessionPort
import com.plasurf.adminapi.auth.application.port.outbound.LoadAdminAccountPort
import com.plasurf.adminapi.auth.domain.AdminAccountStatus
import com.plasurf.adminapi.auth.domain.AdminSessionToken
import com.plasurf.adminapi.auth.domain.AuthenticatedAdmin
import com.plasurf.adminapi.shared.application.port.outbound.TransactionPort
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

@Service
class AdminSessionService(
    private val sessions: AdminSessionPort,
    private val accounts: LoadAdminAccountPort,
    private val transactions: TransactionPort,
    private val clock: Clock,
) : AuthenticateAdminUseCase,
    SignOutAdminUseCase {
    override suspend fun authenticate(sessionToken: String): AuthenticatedAdmin? {
        if (!AdminSessionToken.isWellFormed(sessionToken)) return null
        val tokenHash = AdminSessionToken.hashOf(sessionToken)
        return transactions.inTransaction {
            val now = now()
            val session = sessions.loadByTokenHash(tokenHash)?.takeIf { it.isUsableAt(now) } ?: return@inTransaction null
            val account =
                accounts.loadWithCurrentRoles(session.adminId)?.takeIf { it.status == AdminAccountStatus.ACTIVE }
                    ?: return@inTransaction null
            val touched = session.touchedAt(now)
            // 읽은 뒤 다른 요청이 로그아웃했으면 갱신되지 않는다. 그 세션은 이 요청에서도 쓸 수 없다.
            if (!sessions.touch(touched, now)) return@inTransaction null
            AuthenticatedAdmin(
                sessionId = touched.id,
                adminId = account.id,
                email = account.email,
                roles = account.roles,
                expiresAt = touched.effectiveExpiresAt,
            )
        }
    }

    override suspend fun signOut(sessionId: UUID) {
        transactions.inTransaction { sessions.revoke(sessionId, now()) }
    }

    // PostgreSQL timestamptz는 마이크로초까지 저장한다. 응답의 expiresAt과 저장된 값이 어긋나지 않게 미리 자른다.
    private fun now(): Instant = Instant.now(clock).truncatedTo(ChronoUnit.MICROS)
}
