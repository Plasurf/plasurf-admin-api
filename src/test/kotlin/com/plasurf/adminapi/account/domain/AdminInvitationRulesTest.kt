package com.plasurf.adminapi.account.domain

import com.plasurf.adminapi.account.domain.InvitationSettlement.Record
import com.plasurf.adminapi.account.domain.InvitationSettlement.Stale
import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.shared.mail.MailDeliveryStatus
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.UUID

// plasurf-docs design/authentication.md "초대와 활성화" 2, "초대 메일 접수 확인", design/data-model.md admin_accounts
class AdminInvitationRulesTest {
    private val attemptId = UUID.randomUUID()
    private val issuedAt = Instant.parse("2026-12-15T05:00:00Z")
    private val superadmin = setOf(AdminRole.SUPERADMIN)

    private fun attempt(
        status: AdminAccountStatus = AdminAccountStatus.INVITED,
        lastAttemptId: UUID? = attemptId,
        revoked: Boolean = false,
        delivery: InvitationDeliveryStatus = InvitationDeliveryStatus.PENDING,
    ) = InvitationAttempt(status, lastAttemptId, issuedAt, revoked, InvitationDelivery(delivery, issuedAt))

    private fun settle(
        attempt: InvitationAttempt = attempt(),
        mail: MailDeliveryStatus = MailDeliveryStatus.ACCEPTED,
        issuerRoles: Set<AdminRole>? = superadmin,
        received: Duration = Duration.ofSeconds(3),
        settled: Duration = received,
    ) = AdminInvitationRules.settle(attempt, attemptId, mail, issuerRoles, issuedAt.plus(received), issuedAt.plus(settled))

    @Test
    @DisplayName("최근 시도의 접수가 확인되면 ACCEPTED로 기록하고 링크를 활성화한다")
    fun activatesAcceptedLatestAttempt() {
        assertThat(settle()).isEqualTo(Record(InvitationDeliveryStatus.ACCEPTED, activate = true))
    }

    @Test
    @DisplayName("실패·미확인은 그대로 기록하고 활성화하지 않는다")
    fun recordsFailures() {
        assertThat(settle(mail = MailDeliveryStatus.FAILED)).isEqualTo(Record(InvitationDeliveryStatus.FAILED, activate = false))
        assertThat(settle(mail = MailDeliveryStatus.UNKNOWN)).isEqualTo(Record(InvitationDeliveryStatus.UNKNOWN, activate = false))
    }

    // plasurf-docs design/authentication.md "초대와 활성화" 3: 최초 OWNER 시스템 발급은 발급자 확인을 생략한다.
    @Test
    @DisplayName("최초 OWNER 시스템 발급은 발급자가 없어도 활성화한다")
    fun systemIssuanceSkipsIssuerCheck() {
        assertThat(settle(issuerRoles = null)).isEqualTo(Record(InvitationDeliveryStatus.ACCEPTED, activate = true))
    }

    @Test
    @DisplayName("더 최근 시도가 있거나 이미 결과가 기록됐으면 아무것도 반영하지 않는다")
    fun ignoresStaleAttempt() {
        assertThat(settle(attempt(lastAttemptId = UUID.randomUUID()))).isEqualTo(Stale)
        assertThat(settle(attempt(lastAttemptId = null))).isEqualTo(Stale)
        assertThat(settle(attempt(delivery = InvitationDeliveryStatus.UNKNOWN))).isEqualTo(Stale)
    }

    @Test
    @DisplayName("시도 시작부터 5초가 지나 받은 결과는 접수나 실패여도 UNKNOWN이고 활성화하지 않는다")
    fun deadlinePassedIsUnknown() {
        val unknown = Record(InvitationDeliveryStatus.UNKNOWN, activate = false)
        val late = Duration.ofSeconds(5).plusNanos(1000)

        assertThat(settle(received = Duration.ofSeconds(5))).isEqualTo(Record(InvitationDeliveryStatus.ACCEPTED, activate = true))
        assertThat(settle(received = late)).isEqualTo(unknown)
        assertThat(settle(mail = MailDeliveryStatus.FAILED, received = late)).isEqualTo(unknown)
    }

    @Test
    @DisplayName("시한이 지나 보내지 않은 시도는 FAILED이고, 이미 unknown으로 보이는 1분 뒤부터는 UNKNOWN이다")
    fun unsentIsFailed() {
        fun unsent(after: Duration) =
            AdminInvitationRules.settle(
                attempt(),
                attemptId,
                MailDeliveryStatus.FAILED,
                superadmin,
                receivedAt = null,
                issuedAt.plus(after),
            )

        assertThat(unsent(Duration.ofSeconds(6))).isEqualTo(Record(InvitationDeliveryStatus.FAILED, activate = false))
        assertThat(unsent(Duration.ofSeconds(60))).isEqualTo(Record(InvitationDeliveryStatus.UNKNOWN, activate = false))
    }

    @Test
    @DisplayName("5초 안에 받은 접수는 반영이 늦어도 인정하지만, 이미 unknown으로 보이는 1분 뒤부터는 UNKNOWN이다")
    fun settlingLateKeepsTimelyResultUntilPendingLimit() {
        assertThat(settle(settled = Duration.ofSeconds(59))).isEqualTo(Record(InvitationDeliveryStatus.ACCEPTED, activate = true))
        assertThat(settle(settled = Duration.ofSeconds(60))).isEqualTo(Record(InvitationDeliveryStatus.UNKNOWN, activate = false))
    }

    @Test
    @DisplayName("접수돼도 계정이 활성화됐거나 링크가 폐기됐거나 발급자에게 초대 권한이 없으면 활성화하지 않고 ACCEPTED만 기록한다")
    fun acceptedButNotActivatable() {
        val notActivated = Record(InvitationDeliveryStatus.ACCEPTED, activate = false)
        assertThat(settle(attempt(status = AdminAccountStatus.ACTIVE))).isEqualTo(notActivated)
        assertThat(settle(attempt(revoked = true))).isEqualTo(notActivated)
        assertThat(settle(issuerRoles = emptySet())).isEqualTo(notActivated)
        assertThat(settle(issuerRoles = setOf(AdminRole.OWNER))).isEqualTo(Record(InvitationDeliveryStatus.ACCEPTED, activate = true))
    }

    @Test
    @DisplayName("PENDING은 시작 1분 뒤부터 그 시각의 UNKNOWN으로 보여 주고 다른 상태는 그대로다")
    fun displaysStalePendingAsUnknown() {
        val pending = InvitationDelivery(InvitationDeliveryStatus.PENDING, issuedAt)

        val unknown = InvitationDelivery(InvitationDeliveryStatus.UNKNOWN, issuedAt.plusSeconds(60))
        assertThat(AdminInvitationRules.displayed(pending, issuedAt.plusSeconds(60).minusNanos(1000))).isEqualTo(pending)
        assertThat(AdminInvitationRules.displayed(pending, issuedAt.plusSeconds(60))).isEqualTo(unknown)
        assertThat(AdminInvitationRules.displayed(pending, issuedAt.plusSeconds(3600))).isEqualTo(unknown)
        assertThat(
            AdminInvitationRules.displayed(pending.copy(status = InvitationDeliveryStatus.ACCEPTED), issuedAt.plusSeconds(3600)).status,
        ).isEqualTo(InvitationDeliveryStatus.ACCEPTED)
    }
}
