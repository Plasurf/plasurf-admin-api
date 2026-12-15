package com.plasurf.adminapi.account.adapter.outbound.persistence

import com.plasurf.adminapi.account.application.port.outbound.ChangeAdminRolesPort
import com.plasurf.adminapi.shared.auth.AdminRole
import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.r2dbc.insert
import org.jetbrains.exposed.v1.r2dbc.select
import org.jetbrains.exposed.v1.r2dbc.update
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/** 관리자 역할 부여·해제 쓰기. 호출하는 유스케이스가 연 트랜잭션 안에서 돈다. */
@Component
class AdminRoleChangePersistenceAdapter : ChangeAdminRolesPort {
    override suspend fun lockAccounts(adminIds: Set<UUID>): Set<UUID> {
        if (adminIds.isEmpty()) return emptySet()
        return AccountAdminsTable
            .select(AccountAdminsTable.id)
            .where { AccountAdminsTable.id inList adminIds }
            .orderBy(AccountAdminsTable.id to SortOrder.ASC)
            .forUpdate()
            .toList()
            .map { it[AccountAdminsTable.id] }
            .toSet()
    }

    // 계약의 역할은 OWNER, SUPERADMIN뿐이다. 다른 코드는 조회와 같이 SQL에서 거른다.
    override suspend fun activeAssignmentsOf(adminIds: Set<UUID>): Map<UUID, Map<AdminRole, UUID>> {
        if (adminIds.isEmpty()) return emptyMap()
        return AccountRoleAssignmentsTable
            .select(AccountRoleAssignmentsTable.id, AccountRoleAssignmentsTable.adminAccountId, AccountRoleAssignmentsTable.roleCode)
            .where {
                (AccountRoleAssignmentsTable.adminAccountId inList adminIds) and
                    AccountRoleAssignmentsTable.revokedAt.isNull() and
                    (AccountRoleAssignmentsTable.roleCode inList AdminRole.entries.map { it.name })
            }.toList()
            .groupBy({ it[AccountRoleAssignmentsTable.adminAccountId] }) {
                AdminRole.valueOf(it[AccountRoleAssignmentsTable.roleCode]) to it[AccountRoleAssignmentsTable.id]
            }.mapValues { (_, pairs) -> pairs.toMap() }
    }

    override suspend fun grant(
        adminId: UUID,
        role: AdminRole,
        grantedBy: UUID,
        at: Instant,
    ): UUID {
        val id = UUID.randomUUID()
        AccountRoleAssignmentsTable.insert {
            it[AccountRoleAssignmentsTable.id] = id
            it[adminAccountId] = adminId
            it[roleCode] = role.name
            it[grantedByAdminId] = grantedBy
            it[grantedAt] = at.atOffset(ZoneOffset.UTC)
        }
        return id
    }

    override suspend fun revoke(
        assignmentId: UUID,
        revokedBy: UUID,
        at: Instant,
    ) {
        val updated =
            AccountRoleAssignmentsTable.update({
                (AccountRoleAssignmentsTable.id eq assignmentId) and AccountRoleAssignmentsTable.revokedAt.isNull()
            }) {
                it[revokedByAdminId] = revokedBy
                it[revokedAt] = at.atOffset(ZoneOffset.UTC)
            }
        // 계정 행을 잠근 채 방금 읽은 활성 행이라 바뀌지 않았을 수 없다. 어긋나면 커밋하지 않고 실패한다.
        check(updated == 1) { "역할 부여 이력 $assignmentId 를 해제하지 못함" }
    }

    override suspend fun revokeUnusedInvitationsIssuedBy(
        issuerId: UUID,
        at: Instant,
    ): Int =
        AccountTokensTable.update({
            (AccountTokensTable.issuedByAdminId eq issuerId) and
                (AccountTokensTable.purpose eq INVITATION) and
                AccountTokensTable.consumedAt.isNull() and
                AccountTokensTable.revokedAt.isNull()
        }) {
            it[revokedAt] = at.atOffset(ZoneOffset.UTC)
        }

    private companion object {
        const val INVITATION = "INVITATION"
    }
}
