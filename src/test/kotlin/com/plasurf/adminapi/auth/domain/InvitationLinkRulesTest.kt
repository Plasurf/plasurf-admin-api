package com.plasurf.adminapi.auth.domain

import com.plasurf.adminapi.shared.auth.AdminRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

// plasurf-docs design/authentication.md "초대와 활성화" 3, "관리자 링크 사전 확인"
class InvitationLinkRulesTest {
    private val now = Instant.parse("2026-12-16T00:00:00Z")
    private val link =
        InvitationLinkState(
            tokenId = UUID.randomUUID(),
            adminId = UUID.randomUUID(),
            email = "invitee@example.com",
            accountStatus = AdminAccountStatus.INVITED,
            activatedAt = now.minusSeconds(60),
            expiresAt = now.plusSeconds(60),
            consumedAt = null,
            revokedAt = null,
            issuedBy = UUID.randomUUID(),
        )
    private val superadmin = setOf(AdminRole.SUPERADMIN)

    @Test
    @DisplayName("활성화했고 쓰거나 폐기하지 않았고 만료 전이고 계정이 INVITED이고 발급자에게 초대 권한이 있으면 쓸 수 있다")
    fun usableLink() {
        assertThat(InvitationLinkRules.usable(link, superadmin, now)).isTrue()
        assertThat(InvitationLinkRules.usable(link, setOf(AdminRole.OWNER), now)).isTrue()
    }

    @Test
    @DisplayName("조건 하나라도 어기면 쓸 수 없다. 만료 시각과 같은 순간부터 쓸 수 없다")
    fun unusableLinks() {
        listOf(
            link.copy(activatedAt = null, expiresAt = null),
            link.copy(expiresAt = null),
            link.copy(expiresAt = now),
            link.copy(consumedAt = now),
            link.copy(revokedAt = now),
            link.copy(accountStatus = AdminAccountStatus.ACTIVE),
        ).forEach { assertThat(InvitationLinkRules.usable(it, superadmin, now)).`as`(it.toString()).isFalse() }
        assertThat(InvitationLinkRules.usable(link, emptySet(), now)).isFalse()
    }

    @Test
    @DisplayName("발급자가 없는 시스템 발급 링크는 발급자 권한을 보지 않는다")
    fun systemIssuedLinkSkipsIssuer() {
        assertThat(InvitationLinkRules.usable(link.copy(issuedBy = null), emptySet(), now)).isTrue()
    }

    @Test
    @DisplayName("toString에 이메일이 없다")
    fun hidesEmail() {
        assertThat(link.toString()).doesNotContain("invitee@example.com")
    }
}
