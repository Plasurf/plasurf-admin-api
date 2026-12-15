package com.plasurf.adminapi.account.adapter.outbound.persistence

import com.plasurf.adminapi.account.application.port.outbound.LoadAdminAccountsPort
import com.plasurf.adminapi.account.domain.AdminAccountRecord
import com.plasurf.adminapi.account.domain.AdminAccountStatus
import com.plasurf.adminapi.account.domain.InvitationDelivery
import com.plasurf.adminapi.account.domain.InvitationDeliveryStatus
import com.plasurf.adminapi.account.domain.InvitationLink
import com.plasurf.adminapi.account.domain.RoleAssignmentRecord
import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.shared.page.TimeIdPosition
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.lowerCase
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.r2dbc.select
import org.jetbrains.exposed.v1.r2dbc.selectAll
import org.springframework.stereotype.Component
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

/** 관리자 계정·역할·초대 링크 읽기. 호출하는 유스케이스가 연 트랜잭션 안에서 돈다. */
@Component
class AdminAccountQueryPersistenceAdapter : LoadAdminAccountsPort {
    // CONTRACT-GAP(#38): 목록 정렬 순서가 계약에 없어 created_at DESC, id DESC로 둔다.
    override suspend fun findPage(
        email: String?,
        after: TimeIdPosition?,
        count: Int,
    ): List<AdminAccountRecord> {
        var condition: Op<Boolean> = Op.TRUE
        // 이메일 고유 인덱스가 lower(email)이라 같은 식으로 찾는다 (plasurf-infra V8 uq_admin_accounts_email).
        email?.let { condition = condition and (AccountAdminsTable.email.lowerCase() eq it) }
        after?.let { condition = condition and after(AccountAdminsTable.createdAt, AccountAdminsTable.id, it) }
        return AccountAdminsTable
            .selectAll()
            .where(condition)
            .orderBy(AccountAdminsTable.createdAt to SortOrder.DESC, AccountAdminsTable.id to SortOrder.DESC)
            .limit(count)
            .toList()
            .map { it.toAccount() }
    }

    override suspend fun findById(adminId: UUID): AdminAccountRecord? =
        AccountAdminsTable
            .selectAll()
            .where { AccountAdminsTable.id eq adminId }
            .firstOrNull()
            ?.toAccount()

    override suspend fun activeRolesOf(adminIds: Collection<UUID>): Map<UUID, Set<AdminRole>> {
        if (adminIds.isEmpty()) return emptyMap()
        return AccountRoleAssignmentsTable
            .select(AccountRoleAssignmentsTable.adminAccountId, AccountRoleAssignmentsTable.roleCode)
            .where {
                (AccountRoleAssignmentsTable.adminAccountId inList adminIds) and
                    AccountRoleAssignmentsTable.revokedAt.isNull() and
                    knownRole()
            }.toList()
            .map { row -> row[AccountRoleAssignmentsTable.adminAccountId] to roleOf(row[AccountRoleAssignmentsTable.roleCode]) }
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, roles) -> roles.toSet() }
    }

    // 계정마다 미사용·미폐기 활성 초대 링크는 최대 하나다(plasurf-infra V8 uq_admin_active_invitation). 만료된 링크도 표시한다.
    override suspend fun displayedInvitationsOf(adminIds: Collection<UUID>): Map<UUID, InvitationLink> {
        if (adminIds.isEmpty()) return emptyMap()
        return AccountTokensTable
            .selectAll()
            .where {
                (AccountTokensTable.adminAccountId inList adminIds) and
                    (AccountTokensTable.purpose eq INVITATION) and
                    AccountTokensTable.activatedAt.isNotNull() and
                    AccountTokensTable.consumedAt.isNull() and
                    AccountTokensTable.revokedAt.isNull()
            }.toList()
            .mapNotNull { row ->
                // 활성화한 초대 링크는 만료 시각이 있다(data-model admin_account_tokens.expires_at). 없으면 표시할 수 없어 뺀다.
                val expiresAt = row[AccountTokensTable.expiresAt] ?: return@mapNotNull null
                row[AccountTokensTable.adminAccountId] to
                    InvitationLink(
                        // CONTRACT-GAP(#38): issuedAt이 발급 시각인지 활성화 시각인지 계약에 없어 발급 시각(issued_at)을 쓴다.
                        issuedAt = row[AccountTokensTable.issuedAt].toInstant(),
                        expiresAt = expiresAt.toInstant(),
                        issuedByAdminId = row[AccountTokensTable.issuedByAdminId],
                    )
            }.toMap()
    }

    override suspend fun emailsOf(adminIds: Collection<UUID>): Map<UUID, String> {
        if (adminIds.isEmpty()) return emptyMap()
        return AccountAdminsTable
            .select(AccountAdminsTable.id, AccountAdminsTable.email)
            .where { AccountAdminsTable.id inList adminIds }
            .toList()
            .associate { it[AccountAdminsTable.id] to it[AccountAdminsTable.email] }
    }

    override suspend fun findRoleAssignmentPage(
        adminId: UUID,
        after: TimeIdPosition?,
        count: Int,
    ): List<RoleAssignmentRecord> {
        var condition: Op<Boolean> = (AccountRoleAssignmentsTable.adminAccountId eq adminId) and knownRole()
        after?.let { condition = condition and after(AccountRoleAssignmentsTable.grantedAt, AccountRoleAssignmentsTable.id, it) }
        return AccountRoleAssignmentsTable
            .selectAll()
            .where(condition)
            .orderBy(AccountRoleAssignmentsTable.grantedAt to SortOrder.DESC, AccountRoleAssignmentsTable.id to SortOrder.DESC)
            .limit(count)
            .toList()
            .map { row ->
                RoleAssignmentRecord(
                    id = row[AccountRoleAssignmentsTable.id],
                    role = roleOf(row[AccountRoleAssignmentsTable.roleCode]),
                    grantedAt = row[AccountRoleAssignmentsTable.grantedAt].toInstant(),
                    grantedByAdminId = row[AccountRoleAssignmentsTable.grantedByAdminId],
                    revokedAt = row[AccountRoleAssignmentsTable.revokedAt]?.toInstant(),
                    revokedByAdminId = row[AccountRoleAssignmentsTable.revokedByAdminId],
                )
            }
    }

    private fun ResultRow.toAccount(): AdminAccountRecord {
        val deliveryStatus = this[AccountAdminsTable.invitationDeliveryStatus]
        val deliveryUpdatedAt = this[AccountAdminsTable.invitationDeliveryUpdatedAt]
        return AdminAccountRecord(
            id = this[AccountAdminsTable.id],
            email = this[AccountAdminsTable.email],
            status = AdminAccountStatus.valueOf(this[AccountAdminsTable.status]),
            createdAt = this[AccountAdminsTable.createdAt].toInstant(),
            activatedAt = this[AccountAdminsTable.activatedAt]?.toInstant(),
            invitationDelivery =
                if (deliveryStatus != null && deliveryUpdatedAt != null) {
                    InvitationDelivery(InvitationDeliveryStatus.valueOf(deliveryStatus), deliveryUpdatedAt.toInstant())
                } else {
                    null
                },
        )
    }

    // 계약의 roleCodes는 OWNER, SUPERADMIN뿐이다. admin_roles 코드는 늘어날 수 있어(data-model "최초 OWNER, SUPERADMIN")
    // 다른 코드는 응답에 넣지 않는다. 읽은 뒤 거르면 limit + 1건 계산이 어긋나 다음 페이지가 일찍 끝나므로 SQL에서 거른다.
    private fun knownRole(): Op<Boolean> = AccountRoleAssignmentsTable.roleCode inList AdminRole.entries.map { it.name }

    private fun roleOf(code: String): AdminRole = AdminRole.valueOf(code)

    private companion object {
        const val INVITATION = "INVITATION"

        /** 시각 내림차순, 같으면 ID 내림차순 목록에서 [position] "다음"에 오는 행. */
        fun after(
            time: Column<OffsetDateTime>,
            id: Column<UUID>,
            position: TimeIdPosition,
        ): Op<Boolean> {
            val at = position.at.atOffset(ZoneOffset.UTC)
            return (time less at) or ((time eq at) and (id less position.id))
        }
    }
}
