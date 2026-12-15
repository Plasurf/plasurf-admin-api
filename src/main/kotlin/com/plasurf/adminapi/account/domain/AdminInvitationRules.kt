package com.plasurf.adminapi.account.domain

import com.plasurf.adminapi.shared.auth.AdminPermission
import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.shared.mail.MailDeliveryStatus
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * 초대 발송 결과를 반영할 때 본 계정·시도의 상태. 계정 행을 잠근 뒤 읽는다.
 *
 * @property lastAttemptId 계정의 최근 초대 시도(`admin_accounts.last_invitation_token_id`)
 * @property attemptIssuedAt 그 시도의 링크 발급 시각
 * @property attemptRevoked 그 시도의 링크가 이미 폐기됐는지(예: 발급자가 초대 권한을 잃음)
 * @property delivery 계정에 기록된 최근 발송 상태
 */
data class InvitationAttempt(
    val accountStatus: AdminAccountStatus,
    val lastAttemptId: UUID?,
    val attemptIssuedAt: Instant?,
    val attemptRevoked: Boolean,
    val delivery: InvitationDelivery?,
)

/** 발송 결과를 반영하는 방법. */
sealed interface InvitationSettlement {
    /** 더 최근 시도가 시작됐다. 늦게 받은 결과는 아무것도 바꾸지 않는다. */
    data object Stale : InvitationSettlement

    /** 발송 상태를 [status]로 기록하고, [activate]면 이 시도의 링크를 활성화한다. */
    data class Record(
        val status: InvitationDeliveryStatus,
        val activate: Boolean,
    ) : InvitationSettlement
}

/**
 * 관리자 초대 링크와 발송 상태 규칙.
 * 근거: plasurf-docs design/authentication.md "초대와 활성화" 2, design/data-model.md `admin_accounts`, `admin_account_tokens`,
 * design/api/admin.md "관리자 목록 응답 형식"
 */
object AdminInvitationRules {
    /** 초대 링크는 활성화부터 24시간 뒤 만료한다. */
    val LINK_VALIDITY: Duration = Duration.ofHours(24)

    /**
     * 발송 접수 확인 시한. 시도부터 이 시간이 지나 받은 결과로는 링크를 활성화하지 않고 `UNKNOWN`으로 기록하며, 이 시간이 지난
     * `PENDING`은 `UNKNOWN`으로 보여 준다. CONTRACT-GAP(#44): 시한이 계약에 없어 임시로 1분이다(발송 대기 5초보다 넉넉하게).
     */
    val ACCEPTANCE_DEADLINE: Duration = Duration.ofMinutes(1)

    /**
     * 발송 결과를 반영하는 방법. 결과는 그 시도가 여전히 최근 시도일 때만 반영한다(data-model `admin_accounts`).
     * 접수가 확인돼도 계정이 아직 `INVITED`이고, 링크가 폐기되지 않았고, 발급자에게 초대 권한이 있을 때만 링크를 활성화한다.
     * 메일은 실제로 접수됐으므로 상태는 그대로 `ACCEPTED`로 기록한다.
     */
    fun settle(
        attempt: InvitationAttempt,
        attemptId: UUID,
        mail: MailDeliveryStatus,
        issuerRoles: Set<AdminRole>,
        now: Instant,
    ): InvitationSettlement {
        if (attempt.lastAttemptId != attemptId) return InvitationSettlement.Stale
        val issuedAt = attempt.attemptIssuedAt ?: return InvitationSettlement.Stale
        if (now.isAfter(issuedAt.plus(ACCEPTANCE_DEADLINE))) {
            return InvitationSettlement.Record(InvitationDeliveryStatus.UNKNOWN, activate = false)
        }
        return when (mail) {
            MailDeliveryStatus.FAILED -> {
                InvitationSettlement.Record(InvitationDeliveryStatus.FAILED, activate = false)
            }

            MailDeliveryStatus.UNKNOWN -> {
                InvitationSettlement.Record(InvitationDeliveryStatus.UNKNOWN, activate = false)
            }

            MailDeliveryStatus.ACCEPTED -> {
                InvitationSettlement.Record(
                    InvitationDeliveryStatus.ACCEPTED,
                    activate =
                        attempt.accountStatus == AdminAccountStatus.INVITED &&
                            !attempt.attemptRevoked &&
                            AdminPermission.MANAGE_ADMINS.isGrantedTo(issuerRoles),
                )
            }
        }
    }

    /** 화면에 보여 줄 발송 상태. 시한이 지난 `PENDING`은 결과를 받지 못한 것이라 `UNKNOWN`이다. */
    fun displayed(
        delivery: InvitationDelivery,
        now: Instant,
    ): InvitationDelivery =
        if (delivery.status == InvitationDeliveryStatus.PENDING && now.isAfter(delivery.updatedAt.plus(ACCEPTANCE_DEADLINE))) {
            delivery.copy(status = InvitationDeliveryStatus.UNKNOWN)
        } else {
            delivery
        }
}
