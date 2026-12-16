package com.plasurf.adminapi.auth.domain

import com.plasurf.adminapi.shared.auth.AdminPermission
import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.shared.error.DomainException
import com.plasurf.adminapi.shared.error.ErrorKind
import com.plasurf.adminapi.shared.error.FieldError
import java.time.Instant
import java.util.UUID

/**
 * 토큰으로 찾은 초대 링크와 그 계정. 근거: plasurf-docs design/data-model.md `admin_account_tokens`, `admin_accounts`
 *
 * @property issuedBy 발급한 관리자. 최초 OWNER 시스템 발급은 없다
 */
data class InvitationLinkState(
    val tokenId: UUID,
    val adminId: UUID,
    val email: String,
    val accountStatus: AdminAccountStatus,
    val activatedAt: Instant?,
    val expiresAt: Instant?,
    val consumedAt: Instant?,
    val revokedAt: Instant?,
    val issuedBy: UUID?,
) {
    // 이메일이 예외나 로그로 새지 않게 뺀다.
    override fun toString(): String = "InvitationLinkState(tokenId=$tokenId, adminId=$adminId, accountStatus=$accountStatus)"
}

/**
 * 초대 링크를 쓸 수 있는지. 근거: plasurf-docs design/api/admin.md "초대·비밀번호 재설정 링크 사전 확인",
 * design/authentication.md "초대와 활성화" 3, "관리자 링크 사전 확인"
 */
object InvitationLinkRules {
    /**
     * 발송 접수를 확인해 활성화했고, 쓰거나 폐기하지 않았고, 만료 전이고, 계정이 아직 `INVITED`이고, 발급자에게 지금 초대 권한이
     * 있어야 한다. 최초 OWNER 시스템 발급([InvitationLinkState.issuedBy] 없음)은 발급자 확인을 생략한다.
     *
     * @param issuerRoles 발급자의 현재 활성 역할. 시스템 발급이면 쓰지 않는다
     */
    fun usable(
        link: InvitationLinkState,
        issuerRoles: Set<AdminRole>,
        now: Instant,
    ): Boolean {
        val expiresAt = link.expiresAt ?: return false
        return link.activatedAt != null &&
            link.consumedAt == null &&
            link.revokedAt == null &&
            now.isBefore(expiresAt) &&
            link.accountStatus == AdminAccountStatus.INVITED &&
            (link.issuedBy == null || AdminPermission.MANAGE_ADMINS.isGrantedTo(issuerRoles))
    }
}

/**
 * 링크를 쓸 수 없다: `404 LINK_INVALID`. 없는 토큰, 만료·사용·폐기, 계정 상태, 발급자 권한 상실을 구분하지 않는다.
 * 근거: plasurf-docs design/api/openapi/common.yaml `LinkInvalid`
 */
class LinkInvalidException :
    DomainException(
        kind = ErrorKind.NOT_FOUND,
        code = "LINK_INVALID",
        clientMessage = "링크가 유효하지 않거나 만료되었습니다.",
    )

/**
 * 새 비밀번호가 정책을 어겼다: `400 PASSWORD_INVALID`와 `password` 필드 오류. 같은 링크로 다시 제출할 수 있다.
 * 근거: plasurf-docs design/api/README.md "비밀번호와 사용자명 오류"
 */
class PasswordInvalidException(
    rejection: PasswordRejection,
) : DomainException(
        kind = ErrorKind.INVALID,
        code = "PASSWORD_INVALID",
        clientMessage = "비밀번호 조건을 확인해 주세요.",
        fieldErrors = listOf(FieldError("password", rejection.name)),
    )
