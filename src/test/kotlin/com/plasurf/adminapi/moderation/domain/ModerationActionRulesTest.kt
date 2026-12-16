package com.plasurf.adminapi.moderation.domain

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.UUID

// plasurf-docs design/api/admin.md "노출 제한 또는 해제 기록", policies/product-policy.md "관리자 조치와 근거"
class ModerationActionRulesTest {
    private val profileId = UUID.randomUUID()
    private val post = ReportTarget(ReportTargetType.POST, UUID.randomUUID())
    private val review = ReportTarget(ReportTargetType.REPRESENTATIVE_REVIEW, UUID.randomUUID())
    private val profile = ReportTarget(ReportTargetType.PROFILE, profileId)

    private fun report(
        target: ReportTarget,
        owner: UUID = profileId,
    ) = LinkableReport(UUID.randomUUID(), target, owner)

    @Test
    @DisplayName("판단 근거는 앞뒤 공백을 지우고 NFC로 정규화하며 코드 포인트 1~1,000이어야 한다")
    fun normalizesReason() {
        assertThat(ModerationActionRules.reasonOf("  근거 é ")).isEqualTo("근거 é")
        assertThat(ModerationActionRules.reasonOf("😀".repeat(1000))).hasSize(2000)
        assertThatThrownBy { ModerationActionRules.reasonOf(" \t ") }
            .isInstanceOf(ModerationInvalidException::class.java)
            .satisfies({ assertThat((it as ModerationInvalidException).fieldErrors.single().code).isEqualTo("REQUIRED") })
        assertThatThrownBy { ModerationActionRules.reasonOf("😀".repeat(1001)) }
            .satisfies({ assertThat((it as ModerationInvalidException).fieldErrors.single().code).isEqualTo("TOO_LONG") })
    }

    @Test
    @DisplayName("게시글·대표 리뷰 조치에는 같은 대상의 신고만 연결한다")
    fun contentActionsLinkOwnReports() {
        assertThat(ModerationActionRules.linkable(post, report(post))).isTrue()
        assertThat(ModerationActionRules.linkable(post, report(ReportTarget(ReportTargetType.POST, UUID.randomUUID())))).isFalse()
        assertThat(ModerationActionRules.linkable(post, report(review))).isFalse()
        assertThat(ModerationActionRules.linkable(review, report(review))).isTrue()
        assertThat(ModerationActionRules.linkable(review, report(profile))).isFalse()
    }

    @Test
    @DisplayName("프로필 조치에는 그 프로필 자체의 신고와 신고 당시 그 프로필이 쓴 게시글·리뷰의 신고를 연결한다")
    fun profileActionsLinkAuthoredContent() {
        assertThat(ModerationActionRules.linkable(profile, report(profile))).isTrue()
        assertThat(ModerationActionRules.linkable(profile, report(post))).isTrue()
        assertThat(ModerationActionRules.linkable(profile, report(review))).isTrue()
        assertThat(ModerationActionRules.linkable(profile, report(post, owner = UUID.randomUUID()))).isFalse()
        val otherProfile = ReportTarget(ReportTargetType.PROFILE, UUID.randomUUID())
        assertThat(ModerationActionRules.linkable(profile, report(otherProfile))).isFalse()
    }
}
