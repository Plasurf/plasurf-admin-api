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
 * 근거: plasurf-docs design/authentication.md "초대와 활성화" 2, "초대 메일 접수 확인", design/data-model.md `admin_accounts`, `admin_account_tokens`,
 * design/api/admin.md "관리자 목록 응답 형식"
 */
object AdminInvitationRules {
    /** 초대 링크는 활성화부터 24시간 뒤 만료한다. */
    val LINK_VALIDITY: Duration = Duration.ofHours(24)

    /** 접수 확인 시한. 시도를 `PENDING`으로 저장한 시점부터 이 시간 안에 받은 응답만 반영한다. */
    val ACCEPTANCE_DEADLINE: Duration = Duration.ofSeconds(5)

    /** 시도 시작부터 이 시간이 지나도 남아 있는 `PENDING`(서버 중단 등)은 조회와 재발급에서 `UNKNOWN`으로 본다. */
    val PENDING_LIMIT: Duration = Duration.ofMinutes(1)

    /**
     * 발송 결과를 반영하는 방법. 결과는 그 시도가 여전히 최신 `PENDING`일 때만 반영한다(data-model `admin_accounts`).
     * 응답을 시한([ACCEPTANCE_DEADLINE]) 뒤에 받았거나, 시한 안에 받았어도 반영이 늦어 이미 `UNKNOWN`으로 보이는 시도는
     * `UNKNOWN`으로 기록한다.
     * 접수가 확인돼도 계정이 아직 `INVITED`이고, 링크가 폐기되지 않았고, 발급자에게 초대 권한이 있을 때만 링크를 활성화한다.
     * 메일은 실제로 접수됐으므로 상태는 그대로 `ACCEPTED`로 기록한다.
     *
     * @param issuerRoles 발급자의 현재 활성 역할. 최초 OWNER 시스템 발급은 `null`이고 발급자 확인을 생략한다
     * @param receivedAt 발송 결과를 받은 시각. 계정 행 잠금을 기다린 시간은 시한에 넣지 않는다. 보내지 않았으면 늦을 응답이 없으므로
     *   `null`이고 시한을 보지 않는다
     * @param now 결과를 반영하는 시각
     */
    fun settle(
        attempt: InvitationAttempt,
        attemptId: UUID,
        mail: MailDeliveryStatus,
        issuerRoles: Set<AdminRole>?,
        receivedAt: Instant?,
        now: Instant,
    ): InvitationSettlement {
        if (attempt.lastAttemptId != attemptId || attempt.delivery?.status != InvitationDeliveryStatus.PENDING) {
            return InvitationSettlement.Stale
        }
        val issuedAt = attempt.attemptIssuedAt ?: return InvitationSettlement.Stale
        val late = receivedAt != null && receivedAt.isAfter(issuedAt.plus(ACCEPTANCE_DEADLINE))
        if (late || !now.isBefore(issuedAt.plus(PENDING_LIMIT))) {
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
                            (issuerRoles == null || AdminPermission.MANAGE_ADMINS.isGrantedTo(issuerRoles)),
                )
            }
        }
    }

    /** 화면에 보여 줄 발송 상태. 시작 1분 뒤에도 남은 `PENDING`은 `UNKNOWN`이고, 그 시각은 시도 시작 1분 뒤다. */
    fun displayed(
        delivery: InvitationDelivery,
        now: Instant,
    ): InvitationDelivery {
        // PENDING의 updatedAt은 시도 시작 시각이다(data-model `invitation_delivery_updated_at`).
        val limit = delivery.updatedAt.plus(PENDING_LIMIT)
        return if (delivery.status == InvitationDeliveryStatus.PENDING && !now.isBefore(limit)) {
            InvitationDelivery(InvitationDeliveryStatus.UNKNOWN, limit)
        } else {
            delivery
        }
    }
}
