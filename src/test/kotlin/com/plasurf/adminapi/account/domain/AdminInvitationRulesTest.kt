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

// plasurf-docs design/authentication.md "초대와 활성화" 2, design/data-model.md admin_accounts, CONTRACT-GAP(#44)
class AdminInvitationRulesTest {
    private val attemptId = UUID.randomUUID()
    private val issuedAt = Instant.parse("2026-12-15T05:00:00Z")
    private val superadmin = setOf(AdminRole.SUPERADMIN)

    private fun attempt(
        status: AdminAccountStatus = AdminAccountStatus.INVITED,
        lastAttemptId: UUID? = attemptId,
        revoked: Boolean = false,
    ) = InvitationAttempt(status, lastAttemptId, issuedAt, revoked, InvitationDelivery(InvitationDeliveryStatus.PENDING, issuedAt))

    private fun settle(
        attempt: InvitationAttempt = attempt(),
        mail: MailDeliveryStatus = MailDeliveryStatus.ACCEPTED,
        issuerRoles: Set<AdminRole> = superadmin,
        after: Duration = Duration.ofSeconds(3),
    ) = AdminInvitationRules.settle(attempt, attemptId, mail, issuerRoles, issuedAt.plus(after))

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

    @Test
    @DisplayName("더 최근 시도가 있으면 아무것도 반영하지 않는다")
    fun ignoresStaleAttempt() {
        assertThat(settle(attempt(lastAttemptId = UUID.randomUUID()))).isEqualTo(Stale)
        assertThat(settle(attempt(lastAttemptId = null))).isEqualTo(Stale)
    }

    @Test
    @DisplayName("확인 시한(1분)이 지나 받은 결과는 접수여도 UNKNOWN이고 활성화하지 않는다")
    fun deadlinePassedIsUnknown() {
        assertThat(settle(after = Duration.ofMinutes(1))).isEqualTo(Record(InvitationDeliveryStatus.ACCEPTED, activate = true))
        assertThat(
            settle(after = Duration.ofMinutes(1).plusNanos(1000)),
        ).isEqualTo(Record(InvitationDeliveryStatus.UNKNOWN, activate = false))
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
    @DisplayName("시한이 지난 PENDING만 UNKNOWN으로 보여 주고 다른 상태는 그대로다")
    fun displaysStalePendingAsUnknown() {
        val pending = InvitationDelivery(InvitationDeliveryStatus.PENDING, issuedAt)

        assertThat(AdminInvitationRules.displayed(pending, issuedAt.plusSeconds(60)).status).isEqualTo(InvitationDeliveryStatus.PENDING)
        assertThat(AdminInvitationRules.displayed(pending, issuedAt.plusSeconds(61)).status).isEqualTo(InvitationDeliveryStatus.UNKNOWN)
        assertThat(
            AdminInvitationRules.displayed(pending.copy(status = InvitationDeliveryStatus.ACCEPTED), issuedAt.plusSeconds(3600)).status,
        ).isEqualTo(InvitationDeliveryStatus.ACCEPTED)
    }
}
