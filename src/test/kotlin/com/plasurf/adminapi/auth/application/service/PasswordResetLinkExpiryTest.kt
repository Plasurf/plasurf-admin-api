package com.plasurf.adminapi.auth.application.service

import com.plasurf.adminapi.audit.application.port.inbound.RecordAuditEventCommand
import com.plasurf.adminapi.audit.application.port.inbound.RecordAuditEventUseCase
import com.plasurf.adminapi.auth.application.port.inbound.AdminLinkPurpose
import com.plasurf.adminapi.auth.application.port.inbound.ResetAdminPasswordCommand
import com.plasurf.adminapi.auth.application.port.inbound.ValidateAdminLinkQuery
import com.plasurf.adminapi.auth.application.port.outbound.AdminLinkPort
import com.plasurf.adminapi.auth.application.port.outbound.PasswordHashPort
import com.plasurf.adminapi.auth.application.port.outbound.PasswordResetLinkPort
import com.plasurf.adminapi.auth.application.port.outbound.PasswordResetTarget
import com.plasurf.adminapi.auth.domain.AdminAccountStatus
import com.plasurf.adminapi.auth.domain.AdminPasswordPolicy
import com.plasurf.adminapi.auth.domain.InvitationLinkState
import com.plasurf.adminapi.auth.domain.LinkInvalidException
import com.plasurf.adminapi.auth.domain.PasswordResetLinkState
import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.shared.persistence.TransactionPort
import com.plasurf.adminapi.shared.token.OneTimeToken
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

// 재설정 링크의 만료 경계. plasurf-docs design/authentication.md "관리자 비밀번호 재설정", "관리자 링크 사전 확인"
class PasswordResetLinkExpiryTest {
    private val expiresAt = Instant.parse("2026-12-25T03:30:00Z")
    private val lastUsable = expiresAt.minusNanos(1_000)
    private val token = OneTimeToken.generate()
    private val clock = MovableClock(lastUsable)
    private val resets = FakeResets()
    private val transactions =
        object : TransactionPort {
            override suspend fun <T> inTransaction(block: suspend () -> T): T = block()
        }
    private val finder = AdminLinkFinder(FakeAccounts(), resets, clock)
    private val validation = AdminLinkValidationService(finder, transactions)

    /** 해시를 만드는 동안 할 일. 앞선 확인과 잠근 뒤 재확인 사이에 시간이 흐르게 한다. */
    private var whileHashing: () -> Unit = {}
    private val service =
        AdminPasswordResetService(
            finder,
            FakeAccounts(),
            resets,
            object : PasswordHashPort {
                override suspend fun hash(password: String): String = "new-hash".also { whileHashing() }

                override suspend fun matches(
                    password: String,
                    encoded: String?,
                ): Boolean = error("재설정은 기존 비밀번호를 확인하지 않는다")
            },
            AdminPasswordPolicy(emptySet()),
            object : RecordAuditEventUseCase {
                override suspend fun record(command: RecordAuditEventCommand): UUID = UUID.randomUUID()
            },
            transactions,
            clock,
        )

    private suspend fun validate() = validation.validate(ValidateAdminLinkQuery(AdminLinkPurpose.PASSWORD_RESET, token.value))

    private suspend fun reset() = service.reset(ResetAdminPasswordCommand(token.value, "violet kettle orbits quietly"))

    @Test
    @DisplayName("만료 1마이크로초 전에는 사전 확인과 재설정 모두 된다")
    fun usableJustBeforeExpiry() =
        runTest {
            assertThat(validate().expiresAt).isEqualTo(expiresAt)
            reset()

            assertThat(resets.resetCount).isEqualTo(1)
        }

    @Test
    @DisplayName("만료 시각과 정확히 같으면 사전 확인과 재설정 모두 LINK_INVALID다")
    fun unusableAtExpiry() =
        runTest {
            clock.now = expiresAt

            assertThat(runCatching { validate() }.exceptionOrNull()).isInstanceOf(LinkInvalidException::class.java)
            assertThat(runCatching { reset() }.exceptionOrNull()).isInstanceOf(LinkInvalidException::class.java)
            assertThat(resets.resetCount).isZero()
        }

    @Test
    @DisplayName("처음 확인할 때는 유효했어도 해시하는 사이 만료되면 재확인에서 LINK_INVALID이고 비밀번호를 바꾸지 않는다")
    fun expiresWhileHashing() =
        runTest {
            whileHashing = { clock.now = expiresAt }

            assertThat(runCatching { reset() }.exceptionOrNull()).isInstanceOf(LinkInvalidException::class.java)
            assertThat(resets.resetCount).isZero()
        }

    private class MovableClock(
        var now: Instant,
    ) : Clock() {
        override fun instant(): Instant = now

        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = this
    }

    private inner class FakeResets : PasswordResetLinkPort {
        var resetCount = 0
        private val link = PasswordResetLinkState(UUID.randomUUID(), UUID.randomUUID(), AdminAccountStatus.ACTIVE, expiresAt, null, null)

        override suspend fun find(tokenHash: ByteArray) = link.takeIf { tokenHash.contentEquals(token.hash) }

        override suspend fun reset(
            adminId: UUID,
            tokenId: UUID,
            passwordHash: String,
            at: Instant,
        ): Int {
            resetCount++
            return 0
        }

        override suspend fun lockActiveAccount(email: String): PasswordResetTarget? = error("재설정은 이메일로 계정을 찾지 않는다")

        override suspend fun issue(
            adminId: UUID,
            tokenHash: ByteArray,
            issuedAt: Instant,
            expiresAt: Instant,
        ) = error("재설정은 링크를 발급하지 않는다")
    }

    private class FakeAccounts : AdminLinkPort {
        override suspend fun lockAccounts(adminIds: Set<UUID>) = Unit

        override suspend fun findInvitation(tokenHash: ByteArray): InvitationLinkState? = null

        override suspend fun activeRolesOf(adminId: UUID): Set<AdminRole> = emptySet()

        override suspend fun acceptInvitation(
            adminId: UUID,
            tokenId: UUID,
            passwordHash: String,
            at: Instant,
        ): Int = error("재설정은 초대를 수락하지 않는다")
    }
}
