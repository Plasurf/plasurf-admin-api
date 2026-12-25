package com.plasurf.adminapi.auth.adapter.outbound.persistence

import com.plasurf.adminapi.auth.application.port.outbound.AdminLinkPort
import com.plasurf.adminapi.auth.domain.AdminAccountStatus
import com.plasurf.adminapi.auth.domain.InvitationLinkState
import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.shared.time.toUtcOffset
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.r2dbc.select
import org.jetbrains.exposed.v1.r2dbc.update
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.UUID

/** 일회용 링크 읽기와 초대 수락 쓰기. 호출하는 유스케이스가 연 트랜잭션 안에서 돈다. */
@Component
class AdminLinkPersistenceAdapter : AdminLinkPort {
    override suspend fun findInvitation(tokenHash: ByteArray): InvitationLinkState? =
        AdminAccountTokensTable
            .join(AdminAccountsTable, JoinType.INNER, AdminAccountTokensTable.adminAccountId, AdminAccountsTable.id)
            .select(
                AdminAccountTokensTable.id,
                AdminAccountTokensTable.adminAccountId,
                AdminAccountTokensTable.issuedByAdminId,
                AdminAccountTokensTable.expiresAt,
                AdminAccountTokensTable.activatedAt,
                AdminAccountTokensTable.consumedAt,
                AdminAccountTokensTable.revokedAt,
                AdminAccountsTable.email,
                AdminAccountsTable.status,
            ).where { (AdminAccountTokensTable.tokenHash eq tokenHash) and (AdminAccountTokensTable.purpose eq INVITATION) }
            .firstOrNull()
            ?.let {
                InvitationLinkState(
                    tokenId = it[AdminAccountTokensTable.id],
                    adminId = it[AdminAccountTokensTable.adminAccountId],
                    email = it[AdminAccountsTable.email],
                    accountStatus = AdminAccountStatus.valueOf(it[AdminAccountsTable.status]),
                    activatedAt = it[AdminAccountTokensTable.activatedAt]?.toInstant(),
                    expiresAt = it[AdminAccountTokensTable.expiresAt]?.toInstant(),
                    consumedAt = it[AdminAccountTokensTable.consumedAt]?.toInstant(),
                    revokedAt = it[AdminAccountTokensTable.revokedAt]?.toInstant(),
                    issuedBy = it[AdminAccountTokensTable.issuedByAdminId],
                )
            }

    override suspend fun lockAccounts(adminIds: Set<UUID>) {
        if (adminIds.isEmpty()) return
        AdminAccountsTable
            .select(AdminAccountsTable.id)
            .where { AdminAccountsTable.id inList adminIds }
            .orderBy(AdminAccountsTable.id to SortOrder.ASC)
            .forUpdate()
            .toList()
    }

    // 계약의 역할은 OWNER, SUPERADMIN뿐이다. 다른 코드는 SQL에서 거른다(account와 같은 기준).
    override suspend fun activeRolesOf(adminId: UUID): Set<AdminRole> =
        AdminRoleAssignmentsTable
            .select(AdminRoleAssignmentsTable.roleCode)
            .where {
                (AdminRoleAssignmentsTable.adminAccountId eq adminId) and
                    AdminRoleAssignmentsTable.revokedAt.isNull() and
                    (AdminRoleAssignmentsTable.roleCode inList AdminRole.entries.map { it.name })
            }.toList()
            .map { AdminRole.valueOf(it[AdminRoleAssignmentsTable.roleCode]) }
            .toSet()

    override suspend fun acceptInvitation(
        adminId: UUID,
        tokenId: UUID,
        passwordHash: String,
        at: Instant,
    ): Int {
        val activated =
            AdminAccountsTable.update({
                (AdminAccountsTable.id eq adminId) and
                    (AdminAccountsTable.status eq AdminAccountStatus.INVITED.name)
            }) {
                it[AdminAccountsTable.passwordHash] = passwordHash
                it[status] = AdminAccountStatus.ACTIVE.name
                it[activatedAt] = at.toUtcOffset()
                it[updatedAt] = at.toUtcOffset()
            }
        val consumed =
            AdminAccountTokensTable.update({
                (AdminAccountTokensTable.id eq tokenId) and
                    AdminAccountTokensTable.consumedAt.isNull() and
                    AdminAccountTokensTable.revokedAt.isNull()
            }) { it[consumedAt] = at.toUtcOffset() }
        // 계정 행을 잠근 채 쓸 수 있음을 확인한 링크다. 어긋나면 커밋하지 않고 실패한다.
        check(activated == 1 && consumed == 1) { "초대 수락을 반영하지 못함: account=$adminId" }
        // "다른 미사용 초대 링크 폐기"(authentication.md "초대와 활성화" 3). 활성화 전 시도도 포함한다.
        return AdminAccountTokensTable.update({
            (AdminAccountTokensTable.adminAccountId eq adminId) and
                (AdminAccountTokensTable.purpose eq INVITATION) and
                (AdminAccountTokensTable.id neq tokenId) and
                AdminAccountTokensTable.consumedAt.isNull() and
                AdminAccountTokensTable.revokedAt.isNull()
        }) { it[revokedAt] = at.toUtcOffset() }
    }

    private companion object {
        const val INVITATION = "INVITATION"
    }
}
