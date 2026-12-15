package com.plasurf.adminapi.account.domain

import com.plasurf.adminapi.shared.auth.AdminRole
import java.time.Instant
import java.util.UUID

/** plasurf-docs design/data-model.md `admin_accounts.status` */
enum class AdminAccountStatus {
    INVITED,
    ACTIVE,
}

/** plasurf-docs design/data-model.md `admin_accounts.invitation_delivery_status` */
enum class InvitationDeliveryStatus {
    PENDING,
    ACCEPTED,
    FAILED,
    UNKNOWN,
}

/** 관리 화면에 보여 줄 관리자 계정. 근거: plasurf-docs design/data-model.md `admin_accounts` */
data class AdminAccountRecord(
    val id: UUID,
    val email: String,
    val status: AdminAccountStatus,
    val createdAt: Instant,
    val activatedAt: Instant?,
    val invitationDelivery: InvitationDelivery?,
) {
    // 기본 toString은 이메일을 찍는다. 예외나 로그로 새지 않게 뺀다 (docs/conventions.md "로그").
    override fun toString(): String = "AdminAccountRecord(id=$id, status=$status)"
}

/** 최신 초대 발송 시도의 상태. 발송 시도가 없으면 계정에 없다. */
data class InvitationDelivery(
    val status: InvitationDeliveryStatus,
    val updatedAt: Instant,
)

/**
 * 초대 계정에 표시하는 초대 링크: 발송 접수를 확인해 활성화한 최신 미사용·미폐기 링크. 만료된 뒤에도 표시해 재발급이 필요한지 알 수 있게 한다.
 * 근거: plasurf-docs design/api/admin.md "관리자 목록 응답 형식", design/data-model.md `admin_account_tokens`
 *
 * @property issuedByAdminId 발급한 관리자. 초기 OWNER 시스템 발급은 없다
 */
data class InvitationLink(
    val issuedAt: Instant,
    val expiresAt: Instant,
    val issuedByAdminId: UUID?,
)

/** 역할 부여 이력 한 건. 재부여는 새 이력이다. 근거: plasurf-docs design/data-model.md `admin_role_assignments` */
data class RoleAssignmentRecord(
    val id: UUID,
    val role: AdminRole,
    val grantedAt: Instant,
    val grantedByAdminId: UUID?,
    val revokedAt: Instant?,
    val revokedByAdminId: UUID?,
)
