package com.plasurf.adminapi.account.domain

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.UUID

// plasurf-docs infrastructure/initial-setup.md "재실행"
class FirstOwnerRulesTest {
    private val adminId = UUID.randomUUID()
    private val now = Instant.parse("2026-12-26T00:00:00Z")

    private fun next(
        ownerId: UUID? = adminId,
        status: AdminAccountStatus = AdminAccountStatus.INVITED,
        delivery: InvitationDeliveryStatus = InvitationDeliveryStatus.ACCEPTED,
        deliveredAgo: Duration = Duration.ofHours(1),
        usableLink: Boolean = false,
        reissue: Boolean = false,
    ) = FirstOwnerRules.next(
        FirstOwnerState(
            ownerId,
            FirstOwnerState.Account(adminId, status, InvitationDelivery(delivery, now.minus(deliveredAgo)), usableLink),
        ),
        reissue,
        now,
    )

    @Test
    @DisplayName("계정도 OWNER도 없으면 만든다")
    fun createsWhenNothingExists() {
        listOf(false, true).forEach { reissue ->
            assertThat(FirstOwnerRules.next(FirstOwnerState(null, null), reissue, now)).isEqualTo(FirstOwnerStep.Create)
        }
    }

    @Test
    @DisplayName("다른 이메일에 OWNER가 있으면 승인된 이메일의 계정이 있든 없든 중단한다")
    fun stopsWhenAnotherAccountIsOwner() {
        val other = UUID.randomUUID()
        assertThat(FirstOwnerRules.next(FirstOwnerState(other, null), true, now)).isEqualTo(FirstOwnerStep.OwnerIsAnotherAccount)
        assertThat(next(ownerId = other, reissue = true)).isEqualTo(FirstOwnerStep.OwnerIsAnotherAccount)
    }

    @Test
    @DisplayName("승인된 이메일의 계정이 OWNER가 아니면 역할을 더하지 않고 중단한다")
    fun stopsWhenEmailBelongsToNonOwner() {
        assertThat(next(ownerId = null)).isEqualTo(FirstOwnerStep.EmailInUse)
    }

    @Test
    @DisplayName("이미 활성화한 OWNER면 재발급을 명시해도 할 일이 없다")
    fun activeOwnerIsDone() {
        assertThat(next(status = AdminAccountStatus.ACTIVE, reissue = true)).isEqualTo(FirstOwnerStep.AlreadyActive)
    }

    @Test
    @DisplayName("발송 결과를 기다리는 1분 동안은 이전 링크가 유효하거나 재발급을 명시해도 보내지 않고, 1분이 지나면 새 링크를 발급한다")
    fun waitsForDeliveryInProgress() {
        val pending = InvitationDeliveryStatus.PENDING
        val justBefore = Duration.ofSeconds(59)
        assertThat(next(delivery = pending, deliveredAgo = justBefore)).isEqualTo(FirstOwnerStep.DeliveryInProgress)
        assertThat(next(delivery = pending, deliveredAgo = justBefore, usableLink = true, reissue = true))
            .isEqualTo(FirstOwnerStep.DeliveryInProgress)
        assertThat(next(delivery = pending, deliveredAgo = Duration.ofMinutes(1))).isEqualTo(FirstOwnerStep.Reissue(adminId))
    }

    @Test
    @DisplayName("유효한 링크가 있으면 재발급을 명시할 때만 새 링크를 발급한다")
    fun keepsUsableLinkUnlessReissueIsExplicit() {
        assertThat(next(usableLink = true)).isEqualTo(FirstOwnerStep.LinkStillValid)
        assertThat(next(usableLink = true, reissue = true)).isEqualTo(FirstOwnerStep.Reissue(adminId))
    }

    @Test
    @DisplayName("유효한 링크가 없으면 발송 실패·접수 미확인·만료 모두 같은 계정에 새 링크를 발급한다")
    fun reissuesWhenNoUsableLink() {
        listOf(InvitationDeliveryStatus.FAILED, InvitationDeliveryStatus.UNKNOWN, InvitationDeliveryStatus.ACCEPTED).forEach {
            assertThat(next(delivery = it)).`as`(it.name).isEqualTo(FirstOwnerStep.Reissue(adminId))
        }
    }
}
