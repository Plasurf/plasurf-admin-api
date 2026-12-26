package com.plasurf.adminapi.account.application.port.outbound

import com.plasurf.adminapi.account.domain.AdminAccountStatus
import com.plasurf.adminapi.account.domain.InvitationAttempt
import com.plasurf.adminapi.account.domain.InvitationDeliveryStatus
import com.plasurf.adminapi.shared.mail.MailDeliveryStatus
import java.time.Instant
import java.util.UUID

/**
 * 관리자 초대 쓰기. 모두 호출하는 유스케이스가 연 트랜잭션 안에서 돌고, 계정 행은 호출하는 쪽이 먼저 잠근다
 * ([ChangeAdminRolesPort.lockAccounts]).
 * 근거: plasurf-docs design/data-model.md `admin_accounts`, `admin_account_tokens`
 */
interface AdminInvitationsPort {
    /**
     * 초대 계정(`INVITED`)을 만든다.
     *
     * @return 만들었으면 `true`. 같은 이메일(대소문자 무시)의 계정이 이미 있으면 아무것도 쓰지 않고 `false`
     */
    suspend fun createInvitedAccount(
        adminId: UUID,
        email: String,
        passwordHash: String,
        at: Instant,
    ): Boolean

    /** 재발급 대상의 이메일과 상태. 없으면 `null`. */
    suspend fun targetOf(adminId: UUID): InvitationTarget?

    /**
     * 새 초대 시도를 등록한다. 이전 미활성 시도는 폐기하고(이미 활성화한 링크는 접수 확인까지 유지), 활성화 전 링크를 저장하고,
     * 계정의 최근 시도·`PENDING`·시각을 함께 갱신한다.
     *
     * @param issuedBy 발급한 관리자. 최초 OWNER 시스템 발급은 `null`
     */
    suspend fun startAttempt(
        adminId: UUID,
        attemptId: UUID,
        tokenHash: ByteArray,
        issuedBy: UUID?,
        at: Instant,
    )

    /** 발송 결과를 반영할 때 볼 상태. 계정이 없으면 `null`. */
    suspend fun attemptOf(adminId: UUID): InvitationAttempt?

    /** [attemptId]의 링크를 활성화하고 같은 계정의 다른 활성 초대 링크를 폐기한다. */
    suspend fun activate(
        adminId: UUID,
        attemptId: UUID,
        at: Instant,
        expiresAt: Instant,
    )

    suspend fun recordDelivery(
        adminId: UUID,
        status: InvitationDeliveryStatus,
        at: Instant,
    )
}

data class InvitationTarget(
    val email: String,
    val status: AdminAccountStatus,
) {
    override fun toString(): String = "InvitationTarget(status=$status)"
}

/**
 * 초대 메일 보내기. 링크 주소와 문구는 구현이 만든다. 트랜잭션 밖에서 부른다.
 *
 * `shared/mail/SendMailPort`와 같은 약속이다: 예외를 던지지 않고, 제한 시간(`plasurf.mail.send-timeout`) 안에
 * 접수·실패·미확인 중 하나를 돌려준다. 그래서 유스케이스는 결과를 늘 기록할 수 있다.
 */
interface InvitationMailPort {
    suspend fun send(
        email: String,
        token: String,
    ): MailDeliveryStatus
}
