package com.plasurf.adminapi.auth.domain

import java.time.Duration
import java.time.Instant
import java.util.UUID

/** 토큰으로 찾은 재설정 링크와 그 계정 상태. 근거: plasurf-docs design/data-model.md `admin_account_tokens` */
data class PasswordResetLinkState(
    val tokenId: UUID,
    val adminId: UUID,
    val email: String,
    val accountStatus: AdminAccountStatus,
    val expiresAt: Instant?,
    val consumedAt: Instant?,
    val revokedAt: Instant?,
) {
    // 이메일이 예외나 로그로 새지 않게 뺀다.
    override fun toString(): String = "PasswordResetLinkState(tokenId=$tokenId, adminId=$adminId, accountStatus=$accountStatus)"
}

/** 근거: plasurf-docs design/authentication.md "관리자 비밀번호 재설정", "관리자 링크 사전 확인" */
object PasswordResetLinkRules {
    /** 발급부터 유효한 시간. */
    val VALIDITY: Duration = Duration.ofMinutes(30)

    /** 쓰거나 폐기하지 않았고, 만료 전이고, 계정이 `ACTIVE`여야 한다. */
    fun usable(
        link: PasswordResetLinkState,
        now: Instant,
    ): Boolean =
        link.consumedAt == null &&
            link.revokedAt == null &&
            link.expiresAt?.let(now::isBefore) == true &&
            link.accountStatus == AdminAccountStatus.ACTIVE
}
