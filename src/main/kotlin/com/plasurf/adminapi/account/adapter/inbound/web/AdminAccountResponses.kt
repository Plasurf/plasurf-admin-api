package com.plasurf.adminapi.account.adapter.inbound.web

import com.plasurf.adminapi.account.application.port.inbound.AdminAccountDetailResult
import com.plasurf.adminapi.account.application.port.inbound.AdminAccountSummaryResult
import com.plasurf.adminapi.account.application.port.inbound.AdminRefResult
import com.plasurf.adminapi.account.application.port.inbound.AdminRoleAssignmentResult
import com.plasurf.adminapi.account.domain.InvitationDelivery
import com.plasurf.adminapi.account.domain.InvitationLink
import java.time.Instant
import java.util.UUID

// 계약의 상태 값은 소문자다(invited, active, pending 등). DB 값(대문자 스네이크)을 바꾸는 일은 이 어댑터가 한다 (docs/conventions.md "API 계층").

/** OpenAPI: AdminAccountSummary (목록 항목) */
data class AdminAccountSummaryResponse(
    val id: UUID,
    val email: String,
    val status: String,
    val roleCodes: List<String>,
    val createdAt: Instant,
    val invitation: AdminInvitationLinkView?,
    val invitationDelivery: AdminInvitationDeliveryView?,
) {
    companion object {
        fun from(result: AdminAccountSummaryResult) =
            AdminAccountSummaryResponse(
                id = result.id,
                email = result.email,
                status = result.status.name.lowercase(),
                roleCodes = result.roles.map { it.name }.sorted(),
                createdAt = result.createdAt,
                invitation = result.invitation?.let(AdminInvitationLinkView::from),
                invitationDelivery = result.invitationDelivery?.let(AdminInvitationDeliveryView::from),
            )
    }
}

/** OpenAPI: AdminAccountDetail. 계약의 JSON이 평평해 Summary를 상속하지 않고 필드를 반복한다 (docs/conventions.md "API 계층"). */
data class AdminAccountDetailResponse(
    val id: UUID,
    val email: String,
    val status: String,
    val roleCodes: List<String>,
    val createdAt: Instant,
    val invitation: AdminInvitationLinkView?,
    val invitationDelivery: AdminInvitationDeliveryView?,
    val activatedAt: Instant?,
    val invitationIssuedBy: AdminAccountRefView?,
) {
    companion object {
        fun from(result: AdminAccountDetailResult): AdminAccountDetailResponse {
            val summary = AdminAccountSummaryResponse.from(result.summary)
            return AdminAccountDetailResponse(
                id = summary.id,
                email = summary.email,
                status = summary.status,
                roleCodes = summary.roleCodes,
                createdAt = summary.createdAt,
                invitation = summary.invitation,
                invitationDelivery = summary.invitationDelivery,
                activatedAt = result.activatedAt,
                invitationIssuedBy = result.invitationIssuedBy?.let(AdminAccountRefView::from),
            )
        }
    }
}

/** OpenAPI: AdminRoleAssignment (역할 이력 항목) */
data class AdminRoleAssignmentResponse(
    val id: UUID,
    val roleCode: String,
    val grantedAt: Instant,
    val grantedBy: AdminAccountRefView?,
    val revokedAt: Instant?,
    val revokedBy: AdminAccountRefView?,
) {
    companion object {
        fun from(result: AdminRoleAssignmentResult) =
            AdminRoleAssignmentResponse(
                id = result.id,
                roleCode = result.role.name,
                grantedAt = result.grantedAt,
                grantedBy = result.grantedBy?.let(AdminAccountRefView::from),
                revokedAt = result.revokedAt,
                revokedBy = result.revokedBy?.let(AdminAccountRefView::from),
            )
    }
}

/** OpenAPI: AdminInvitationLink */
data class AdminInvitationLinkView(
    val issuedAt: Instant,
    val expiresAt: Instant,
) {
    companion object {
        fun from(link: InvitationLink) = AdminInvitationLinkView(link.issuedAt, link.expiresAt)
    }
}

/** OpenAPI: AdminInvitationDelivery */
data class AdminInvitationDeliveryView(
    val status: String,
    val updatedAt: Instant,
) {
    companion object {
        fun from(delivery: InvitationDelivery) = AdminInvitationDeliveryView(delivery.status.name.lowercase(), delivery.updatedAt)
    }
}

/** OpenAPI: AdminAccountRef */
data class AdminAccountRefView(
    val id: UUID,
    val email: String,
) {
    companion object {
        fun from(ref: AdminRefResult) = AdminAccountRefView(ref.id, ref.email)
    }
}
