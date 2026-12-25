package com.plasurf.adminapi.auth.application.port.outbound

import com.plasurf.adminapi.auth.domain.PasswordResetLinkState
import com.plasurf.adminapi.shared.mail.MailDeliveryStatus
import java.time.Instant
import java.util.UUID

/**
 * 재설정 링크 발급과 사용. 모두 호출하는 유스케이스가 연 트랜잭션 안에서 부른다.
 * 근거: plasurf-docs design/data-model.md `admin_account_tokens`
 */
interface PasswordResetLinkPort {
    /**
     * 이메일로 `ACTIVE` 계정을 찾아 그 행을 잠근다. 없으면 `null`.
     *
     * @param email 정규화한 이메일
     */
    suspend fun lockActiveAccount(email: String): PasswordResetTarget?

    /** 계정의 이전 미사용 재설정 링크를 폐기하고 새 링크를 저장한다. 계정 행을 잠근 뒤 부른다. */
    suspend fun issue(
        adminId: UUID,
        tokenHash: ByteArray,
        issuedAt: Instant,
        expiresAt: Instant,
    )

    /** 토큰 해시로 재설정 링크를 찾는다. 없으면 `null`. */
    suspend fun find(tokenHash: ByteArray): PasswordResetLinkState?

    /**
     * 비밀번호를 바꾸고 링크를 소비하고 계정의 폐기되지 않은 세션을 모두 폐기한다. 계정 행을 잠근 뒤 부른다.
     *
     * @return 폐기한 세션 수
     */
    suspend fun reset(
        adminId: UUID,
        tokenId: UUID,
        passwordHash: String,
        at: Instant,
    ): Int
}

/** @property email 메일을 받을 등록 이메일 */
data class PasswordResetTarget(
    val adminId: UUID,
    val email: String,
) {
    override fun toString(): String = "PasswordResetTarget(adminId=$adminId)"
}

/** 재설정 메일 보내기. 링크 주소와 문구는 구현이 만든다. `SendMailPort`와 같은 약속이고 트랜잭션 밖에서 부른다. */
interface PasswordResetMailPort {
    suspend fun send(
        email: String,
        token: String,
    ): MailDeliveryStatus
}
