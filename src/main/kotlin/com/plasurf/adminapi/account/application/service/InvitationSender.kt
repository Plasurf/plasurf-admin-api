package com.plasurf.adminapi.account.application.service

import com.plasurf.adminapi.account.application.port.outbound.AdminInvitationsPort
import com.plasurf.adminapi.account.application.port.outbound.ChangeAdminRolesPort
import com.plasurf.adminapi.account.application.port.outbound.InvitationMailPort
import com.plasurf.adminapi.account.domain.AdminAccountNotFoundException
import com.plasurf.adminapi.account.domain.AdminInvitationRules
import com.plasurf.adminapi.account.domain.InvitationDelivery
import com.plasurf.adminapi.account.domain.InvitationSettlement
import com.plasurf.adminapi.shared.mail.MailDeliveryStatus
import com.plasurf.adminapi.shared.persistence.TransactionPort
import com.plasurf.adminapi.shared.time.nowInMicros
import com.plasurf.adminapi.shared.token.IssuedOneTimeToken
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.time.toKotlinDuration

/**
 * 초대 시도 하나의 처리 결과.
 *
 * @property linkActivated 이 시도의 링크를 활성화했는지. 접수됐어도 그 사이 계정이 활성화됐으면 활성화하지 않는다
 */
data class DeliveredInvitation(
    val delivery: InvitationDelivery,
    val linkActivated: Boolean,
)

/**
 * 등록한 초대 시도의 메일을 보내고 결과를 반영한다. 시도를 저장한 트랜잭션이 커밋된 뒤, 트랜잭션 밖에서 부른다.
 * 근거: plasurf-docs design/authentication.md "초대 메일 접수 확인". 반영 규칙은 [AdminInvitationRules.settle]이다.
 */
@Service
class InvitationSender(
    private val invitations: AdminInvitationsPort,
    private val roles: ChangeAdminRolesPort,
    private val mail: InvitationMailPort,
    private val transactions: TransactionPort,
    private val clock: Clock,
) {
    /**
     * 메일을 보내고 결과를 반영한다. 반영한(또는 더 최근 시도가 이미 기록한) 발송 상태를 돌려준다.
     *
     * 요청이 취소돼도(관리자 웹이 연결을 끊음) 끝까지 반영한다. 메일은 이미 접수됐을 수 있는데 반영하지 않으면, 받은 사람은
     * 링크를 받았지만 링크가 활성화되지 않는다. 발송 대기는 제한 시간(5초) 안에 끝나므로 취소된 요청을 오래 붙잡지 않는다.
     *
     * @param startedAt 시도를 `PENDING`으로 저장한 시각(`startAttempt`에 넘긴 값). 접수 시한을 여기서부터 센다
     * @param issuerId 발급한 관리자. 최초 OWNER 시스템 발급은 `null`
     */
    suspend fun deliver(
        adminId: UUID,
        email: String,
        attemptId: UUID,
        token: IssuedOneTimeToken,
        startedAt: Instant,
        issuerId: UUID?,
    ): DeliveredInvitation =
        withContext(NonCancellable) {
            val remaining = Duration.between(clock.instant(), startedAt.plus(AdminInvitationRules.ACCEPTANCE_DEADLINE))
            if (remaining.isPositive) {
                val sent = send(email, token, remaining)
                settle(adminId, attemptId, sent, receivedAt = clock.nowInMicros(), issuerId)
            } else {
                // 지금 보내면 접수돼도 활성화할 수 없는 링크가 나간다. 보내지 않은 것이 확실하므로 실패다.
                log.warn("커밋이 늦어 접수 시한이 지난 초대 메일을 보내지 않았다: account={}", adminId)
                settle(adminId, attemptId, MailDeliveryStatus.FAILED, receivedAt = null, issuerId)
            }
        }

    /**
     * 접수 시한까지 남은 시간([remaining])만 기다린다. 발송기의 제한 시간(`plasurf.mail.send-timeout`)은 발송 시작부터 세므로 따로 줄인다.
     *
     * 발송 포트는 예외를 던지지 않기로 했지만(`InvitationMailPort`), 구현(문구 조립, 이후의 운영 발송 어댑터)에 버그가 있어도
     * 결과는 기록해야 한다. 접수됐는지 알 수 없으므로 `UNKNOWN`으로 보고 링크는 활성화하지 않는다(재발급으로 다시 보낸다).
     */
    private suspend fun send(
        email: String,
        token: IssuedOneTimeToken,
        remaining: Duration,
    ): MailDeliveryStatus =
        try {
            withTimeoutOrNull(remaining.toKotlinDuration()) { mail.send(email, token.value) }
                ?: MailDeliveryStatus.UNKNOWN.also { log.warn("초대 메일의 접수를 시한 안에 확인하지 못했다") }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 예외 메시지에 받는 주소가 들어 있을 수 있어 종류만 남긴다.
            log.error("초대 메일 발송기가 예외를 던져 접수 미확인으로 기록한다: cause={}", e.javaClass.name)
            MailDeliveryStatus.UNKNOWN
        }

    private suspend fun settle(
        adminId: UUID,
        attemptId: UUID,
        sent: MailDeliveryStatus,
        receivedAt: Instant?,
        issuerId: UUID?,
    ): DeliveredInvitation =
        transactions.inTransaction {
            roles.lockAccounts(setOfNotNull(adminId, issuerId))
            val attempt = invitations.attemptOf(adminId) ?: throw AdminAccountNotFoundException()
            val issuerRoles = issuerId?.let { roles.activeAssignmentsOf(setOf(it))[it]?.keys.orEmpty() }
            val now = clock.nowInMicros()
            when (val settlement = AdminInvitationRules.settle(attempt, attemptId, sent, issuerRoles, receivedAt, now)) {
                // 더 최근 시도가 이미 PENDING 이상을 기록했다. 그 상태를 그대로 돌려준다.
                InvitationSettlement.Stale -> {
                    DeliveredInvitation(checkNotNull(attempt.delivery) { "최근 초대 시도에 발송 상태가 없음" }, linkActivated = false)
                }

                is InvitationSettlement.Record -> {
                    if (settlement.activate) invitations.activate(adminId, attemptId, now, now.plus(AdminInvitationRules.LINK_VALIDITY))
                    invitations.recordDelivery(adminId, settlement.status, now)
                    DeliveredInvitation(InvitationDelivery(settlement.status, now), settlement.activate)
                }
            }
        }

    private companion object {
        val log: Logger = LoggerFactory.getLogger(InvitationSender::class.java)
    }
}
