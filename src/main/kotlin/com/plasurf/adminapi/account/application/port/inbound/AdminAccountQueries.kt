package com.plasurf.adminapi.account.application.port.inbound

import com.plasurf.adminapi.account.domain.AdminAccountStatus
import com.plasurf.adminapi.account.domain.InvitationDelivery
import com.plasurf.adminapi.account.domain.InvitationLink
import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.shared.auth.AuthenticatedAdmin
import com.plasurf.adminapi.shared.page.PageLimit
import com.plasurf.adminapi.shared.page.PageSlice
import com.plasurf.adminapi.shared.page.TimeIdPosition
import java.time.Instant
import java.util.UUID

/** 관리자 목록. 근거: plasurf-docs design/api/admin.md "관리자 목록 조회" */
interface ListAdminAccountsUseCase {
    suspend fun list(query: ListAdminAccountsQuery): PageSlice<AdminAccountSummaryResult, TimeIdPosition>
}

/** 관리자 상세. 근거: plasurf-docs design/api/admin.md "관리자 계정 상세 조회" */
interface GetAdminAccountUseCase {
    /** @throws com.plasurf.adminapi.account.domain.AdminAccountNotFoundException 대상이 없을 때 */
    suspend fun get(query: GetAdminAccountQuery): AdminAccountDetailResult
}

/** 관리자 역할 부여·해제 이력. 근거: plasurf-docs design/api/admin.md "관리자 역할 이력 조회" */
interface ListAdminRoleAssignmentsUseCase {
    /** @throws com.plasurf.adminapi.account.domain.AdminAccountNotFoundException 대상이 없을 때 */
    suspend fun list(query: ListAdminRoleAssignmentsQuery): PageSlice<AdminRoleAssignmentResult, TimeIdPosition>
}

/**
 * @property email 정리한 이메일. 같은 정규화 이메일의 계정만 찾는다
 * @property after 이전 페이지 마지막 계정의 위치. 첫 페이지는 `null`
 */
data class ListAdminAccountsQuery(
    val actor: AuthenticatedAdmin,
    val email: String?,
    val after: TimeIdPosition?,
    val limit: PageLimit,
) {
    override fun toString(): String = "ListAdminAccountsQuery(actor=$actor, email=<hidden>, after=$after, limit=$limit)"
}

data class GetAdminAccountQuery(
    val actor: AuthenticatedAdmin,
    val adminId: UUID,
)

/** @property after 이전 페이지 마지막 이력의 위치. 첫 페이지는 `null` */
data class ListAdminRoleAssignmentsQuery(
    val actor: AuthenticatedAdmin,
    val adminId: UUID,
    val after: TimeIdPosition?,
    val limit: PageLimit,
)

/**
 * @property invitation 초대 계정의 표시할 초대 링크. 없거나 활성 계정이면 `null`
 * @property invitationDelivery 최신 초대 발송 상태. 발송 시도가 없으면 `null`
 */
data class AdminAccountSummaryResult(
    val id: UUID,
    val email: String,
    val status: AdminAccountStatus,
    val roles: Set<AdminRole>,
    val createdAt: Instant,
    val invitation: InvitationLink?,
    val invitationDelivery: InvitationDelivery?,
) {
    override fun toString(): String = "AdminAccountSummaryResult(id=$id, status=$status, roles=$roles)"
}

/** @property invitationIssuedBy 표시 중인 초대 링크를 발급한 관리자. 링크나 발급자가 없으면 `null` */
data class AdminAccountDetailResult(
    val summary: AdminAccountSummaryResult,
    val activatedAt: Instant?,
    val invitationIssuedBy: AdminRefResult?,
)

data class AdminRefResult(
    val id: UUID,
    val email: String,
) {
    override fun toString(): String = "AdminRefResult(id=$id)"
}

/** @property grantedBy 부여한 관리자. 초기 시스템 부여는 `null` */
data class AdminRoleAssignmentResult(
    val id: UUID,
    val role: AdminRole,
    val grantedAt: Instant,
    val grantedBy: AdminRefResult?,
    val revokedAt: Instant?,
    val revokedBy: AdminRefResult?,
)
