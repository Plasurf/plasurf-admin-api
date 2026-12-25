package com.plasurf.adminapi.auth.adapter.outbound.persistence

import com.plasurf.adminapi.auth.application.port.outbound.PasswordResetLinkPort
import com.plasurf.adminapi.auth.application.port.outbound.PasswordResetTarget
import com.plasurf.adminapi.auth.domain.AdminAccountStatus
import com.plasurf.adminapi.auth.domain.PasswordResetLinkState
import com.plasurf.adminapi.shared.time.toUtcOffset
import kotlinx.coroutines.flow.firstOrNull
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.lowerCase
import org.jetbrains.exposed.v1.r2dbc.insert
import org.jetbrains.exposed.v1.r2dbc.select
import org.jetbrains.exposed.v1.r2dbc.update
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.UUID

/** `admin_account_tokens`의 재설정 링크. 호출하는 유스케이스가 연 트랜잭션 안에서 돈다. */
@Component
class PasswordResetLinkPersistenceAdapter : PasswordResetLinkPort {
    // 이메일 고유 인덱스가 lower(email)이라 같은 식으로 찾는다 (plasurf-infra V8 uq_admin_accounts_email).
    override suspend fun lockActiveAccount(email: String): PasswordResetTarget? =
        AdminAccountsTable
            .select(AdminAccountsTable.id, AdminAccountsTable.email)
            .where {
                (AdminAccountsTable.email.lowerCase() eq email) and (AdminAccountsTable.status eq AdminAccountStatus.ACTIVE.name)
            }.forUpdate()
            .firstOrNull()
            ?.let { PasswordResetTarget(it[AdminAccountsTable.id], it[AdminAccountsTable.email]) }

    // 계정마다 미사용·미폐기 재설정 링크는 하나뿐이다(uq_admin_active_reset). 만료된 링크도 이 조건에 걸려 먼저 폐기한다.
    override suspend fun issue(
        adminId: UUID,
        tokenHash: ByteArray,
        issuedAt: Instant,
        expiresAt: Instant,
    ) {
        AdminAccountTokensTable.update({
            (AdminAccountTokensTable.adminAccountId eq adminId) and
                (AdminAccountTokensTable.purpose eq PASSWORD_RESET) and
                AdminAccountTokensTable.consumedAt.isNull() and
                AdminAccountTokensTable.revokedAt.isNull()
        }) { it[revokedAt] = issuedAt.toUtcOffset() }
        AdminAccountTokensTable.insert {
            it[id] = UUID.randomUUID()
            it[adminAccountId] = adminId
            it[purpose] = PASSWORD_RESET
            it[AdminAccountTokensTable.tokenHash] = tokenHash
            it[AdminAccountTokensTable.issuedAt] = issuedAt.toUtcOffset()
            it[AdminAccountTokensTable.expiresAt] = expiresAt.toUtcOffset()
        }
    }

    override suspend fun find(tokenHash: ByteArray): PasswordResetLinkState? =
        AdminAccountTokensTable
            .join(AdminAccountsTable, JoinType.INNER, AdminAccountTokensTable.adminAccountId, AdminAccountsTable.id)
            .select(
                AdminAccountTokensTable.id,
                AdminAccountTokensTable.adminAccountId,
                AdminAccountTokensTable.expiresAt,
                AdminAccountTokensTable.consumedAt,
                AdminAccountTokensTable.revokedAt,
                AdminAccountsTable.email,
                AdminAccountsTable.status,
            ).where { (AdminAccountTokensTable.tokenHash eq tokenHash) and (AdminAccountTokensTable.purpose eq PASSWORD_RESET) }
            .firstOrNull()
            ?.let {
                PasswordResetLinkState(
                    tokenId = it[AdminAccountTokensTable.id],
                    adminId = it[AdminAccountTokensTable.adminAccountId],
                    email = it[AdminAccountsTable.email],
                    accountStatus = AdminAccountStatus.valueOf(it[AdminAccountsTable.status]),
                    expiresAt = it[AdminAccountTokensTable.expiresAt]?.toInstant(),
                    consumedAt = it[AdminAccountTokensTable.consumedAt]?.toInstant(),
                    revokedAt = it[AdminAccountTokensTable.revokedAt]?.toInstant(),
                )
            }

    override suspend fun reset(
        adminId: UUID,
        tokenId: UUID,
        passwordHash: String,
        at: Instant,
    ): Int {
        val changed =
            AdminAccountsTable.update({
                (AdminAccountsTable.id eq adminId) and (AdminAccountsTable.status eq AdminAccountStatus.ACTIVE.name)
            }) {
                it[AdminAccountsTable.passwordHash] = passwordHash
                it[updatedAt] = at.toUtcOffset()
            }
        val consumed =
            AdminAccountTokensTable.update({
                (AdminAccountTokensTable.id eq tokenId) and
                    AdminAccountTokensTable.consumedAt.isNull() and
                    AdminAccountTokensTable.revokedAt.isNull()
            }) { it[consumedAt] = at.toUtcOffset() }
        // 계정 행을 잠근 채 쓸 수 있음을 확인한 링크다. 어긋나면 커밋하지 않고 실패한다.
        check(changed == 1 && consumed == 1) { "비밀번호 재설정을 반영하지 못함: account=$adminId" }
        return AdminSessionsTable.update({
            (AdminSessionsTable.adminAccountId eq adminId) and AdminSessionsTable.revokedAt.isNull()
        }) { it[revokedAt] = at.toUtcOffset() }
    }

    private companion object {
        const val PASSWORD_RESET = "PASSWORD_RESET"
    }
}
