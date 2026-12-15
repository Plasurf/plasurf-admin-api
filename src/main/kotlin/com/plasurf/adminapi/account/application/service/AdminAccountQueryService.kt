package com.plasurf.adminapi.account.application.service

import com.plasurf.adminapi.account.application.port.inbound.AdminAccountDetailResult
import com.plasurf.adminapi.account.application.port.inbound.AdminAccountSummaryResult
import com.plasurf.adminapi.account.application.port.inbound.AdminRefResult
import com.plasurf.adminapi.account.application.port.inbound.AdminRoleAssignmentResult
import com.plasurf.adminapi.account.application.port.inbound.GetAdminAccountQuery
import com.plasurf.adminapi.account.application.port.inbound.GetAdminAccountUseCase
import com.plasurf.adminapi.account.application.port.inbound.ListAdminAccountsQuery
import com.plasurf.adminapi.account.application.port.inbound.ListAdminAccountsUseCase
import com.plasurf.adminapi.account.application.port.inbound.ListAdminRoleAssignmentsQuery
import com.plasurf.adminapi.account.application.port.inbound.ListAdminRoleAssignmentsUseCase
import com.plasurf.adminapi.account.application.port.outbound.LoadAdminAccountsPort
import com.plasurf.adminapi.account.domain.AdminAccountNotFoundException
import com.plasurf.adminapi.account.domain.AdminAccountRecord
import com.plasurf.adminapi.account.domain.AdminAccountStatus
import com.plasurf.adminapi.account.domain.AdminInvitationRules
import com.plasurf.adminapi.shared.auth.AdminPermission
import com.plasurf.adminapi.shared.page.PageSlice
import com.plasurf.adminapi.shared.page.TimeIdPosition
import com.plasurf.adminapi.shared.persistence.TransactionPort
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.util.UUID

/**
 * 관리자 목록·상세·역할 이력 조회. 근거: plasurf-docs design/api/admin.md "관리자 초대와 역할"
 *
 * - 세 조회 모두 관리자 관리 권한(OWNER·SUPERADMIN)이 필요하다. 권한은 대상 존재 확인보다 먼저 본다. 그래야 권한 없는 관리자에게
 *   계정이 있는지가 `403`과 `404`의 차이로 드러나지 않는다.
 * - 한 페이지와 그에 딸린 역할·초대 링크를 한 트랜잭션에서 읽어 서로 어긋나지 않게 한다.
 */
@Service
class AdminAccountQueryService(
    private val accounts: LoadAdminAccountsPort,
    private val transactions: TransactionPort,
    private val clock: Clock,
) : ListAdminAccountsUseCase,
    GetAdminAccountUseCase,
    ListAdminRoleAssignmentsUseCase {
    override suspend fun list(query: ListAdminAccountsQuery): PageSlice<AdminAccountSummaryResult, TimeIdPosition> {
        query.actor.requirePermission(AdminPermission.MANAGE_ADMINS)
        return transactions.inTransaction {
            val page =
                PageSlice.of(accounts.findPage(query.email, query.after, query.limit.fetchSize), query.limit) {
                    TimeIdPosition(it.createdAt, it.id)
                }
            val summaries = summariesOf(page.items)
            page.map { summaries.getValue(it.id) }
        }
    }

    override suspend fun get(query: GetAdminAccountQuery): AdminAccountDetailResult {
        query.actor.requirePermission(AdminPermission.MANAGE_ADMINS)
        return transactions.inTransaction {
            val account = accounts.findById(query.adminId) ?: throw AdminAccountNotFoundException()
            val summary = summariesOf(listOf(account)).getValue(account.id)
            val issuer = summary.invitation?.issuedByAdminId
            AdminAccountDetailResult(
                summary = summary,
                activatedAt = account.activatedAt,
                invitationIssuedBy = issuer?.let { refsOf(listOf(it))[it] },
            )
        }
    }

    override suspend fun list(query: ListAdminRoleAssignmentsQuery): PageSlice<AdminRoleAssignmentResult, TimeIdPosition> {
        query.actor.requirePermission(AdminPermission.MANAGE_ADMINS)
        return transactions.inTransaction {
            accounts.findById(query.adminId) ?: throw AdminAccountNotFoundException()
            val page =
                PageSlice.of(accounts.findRoleAssignmentPage(query.adminId, query.after, query.limit.fetchSize), query.limit) {
                    TimeIdPosition(it.grantedAt, it.id)
                }
            val refs = refsOf(page.items.flatMap { listOfNotNull(it.grantedByAdminId, it.revokedByAdminId) })
            page.map {
                AdminRoleAssignmentResult(
                    id = it.id,
                    role = it.role,
                    grantedAt = it.grantedAt,
                    grantedBy = it.grantedByAdminId?.let(refs::get),
                    revokedAt = it.revokedAt,
                    revokedBy = it.revokedByAdminId?.let(refs::get),
                )
            }
        }
    }

    // 초대 링크는 초대 계정에만 표시한다. 활성 계정의 링크는 이미 소비됐고 응답에서 null이다.
    private suspend fun summariesOf(records: List<AdminAccountRecord>): Map<UUID, AdminAccountSummaryResult> {
        val ids = records.map { it.id }
        val roles = accounts.activeRolesOf(ids)
        val invitations = accounts.displayedInvitationsOf(records.filter { it.status == AdminAccountStatus.INVITED }.map { it.id })
        // CONTRACT-GAP(#44): 확인 시한(1분)이 지난 PENDING은 결과를 받지 못한 것이라 unknown으로 보여 준다.
        val now = Instant.now(clock)
        return records.associate { account ->
            account.id to
                AdminAccountSummaryResult(
                    id = account.id,
                    email = account.email,
                    status = account.status,
                    roles = roles[account.id].orEmpty(),
                    createdAt = account.createdAt,
                    invitation = invitations[account.id],
                    invitationDelivery = account.invitationDelivery?.let { AdminInvitationRules.displayed(it, now) },
                )
        }
    }

    private suspend fun refsOf(adminIds: List<UUID>): Map<UUID, AdminRefResult> =
        if (adminIds.isEmpty()) {
            emptyMap()
        } else {
            accounts.emailsOf(adminIds.toSet()).mapValues { (id, email) -> AdminRefResult(id, email) }
        }
}
