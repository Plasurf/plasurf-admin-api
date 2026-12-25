package com.plasurf.adminapi.auth.application.service

import com.plasurf.adminapi.audit.application.port.inbound.RecordAuditEventCommand
import com.plasurf.adminapi.audit.application.port.inbound.RecordAuditEventUseCase
import com.plasurf.adminapi.auth.application.port.inbound.AcceptAdminInvitationCommand
import com.plasurf.adminapi.auth.application.port.inbound.AdminLinkPurpose
import com.plasurf.adminapi.auth.application.port.inbound.ResetAdminPasswordCommand
import com.plasurf.adminapi.auth.application.port.inbound.ValidateAdminLinkQuery
import com.plasurf.adminapi.auth.application.port.outbound.AdminLinkPort
import com.plasurf.adminapi.auth.application.port.outbound.LoginThrottleKeyPort
import com.plasurf.adminapi.auth.application.port.outbound.LoginThrottlePort
import com.plasurf.adminapi.auth.application.port.outbound.PasswordHashPort
import com.plasurf.adminapi.auth.application.port.outbound.PasswordResetLinkPort
import com.plasurf.adminapi.auth.application.port.outbound.PasswordResetTarget
import com.plasurf.adminapi.auth.domain.AdminAccountStatus
import com.plasurf.adminapi.auth.domain.AdminPasswordPolicy
import com.plasurf.adminapi.auth.domain.InvitationLinkState
import com.plasurf.adminapi.auth.domain.LinkInvalidException
import com.plasurf.adminapi.auth.domain.LoginThrottleKeys
import com.plasurf.adminapi.auth.domain.PasswordResetLinkState
import com.plasurf.adminapi.auth.domain.SourceAddress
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

// 재설정·초대 링크의 만료 경계와, 만료를 판정한 시각으로 기록하는지. plasurf-docs design/authentication.md
// "관리자 비밀번호 재설정", "초대와 활성화" 3, "관리자 링크 사전 확인"
class AdminLinkExpiryTest {
    private val expiresAt = Instant.parse("2026-12-25T03:30:00Z")
    private val lastUsable = expiresAt.minusNanos(1_000)
    private val token = OneTimeToken.generate()
    private val clock = MovableClock(lastUsable)
    private val resets = FakeResets()
    private val transactions =
        object : TransactionPort {
            override suspend fun <T> inTransaction(block: suspend () -> T): T = block()
        }
    private val accounts = FakeAccounts()
    private val finder = AdminLinkFinder(accounts, resets, clock)
    private val validation = AdminLinkValidationService(finder, transactions)

    /** 해시를 만드는 동안 할 일. 앞선 확인과 잠근 뒤 재확인 사이에 시간이 흐르게 한다. */
    private var whileHashing: () -> Unit = {}
    private val passwords =
        object : PasswordHashPort {
            override suspend fun hash(password: String): String = "new-hash".also { whileHashing() }

            override suspend fun matches(
                password: String,
                encoded: String?,
            ): Boolean = error("링크로 비밀번호를 정할 때는 기존 비밀번호를 확인하지 않는다")
        }
    private val policy = AdminPasswordPolicy(emptySet())
    private val auditedAt = mutableListOf<Instant>()
    private val audit =
        object : RecordAuditEventUseCase {
            override suspend fun record(command: RecordAuditEventCommand): UUID {
                auditedAt += command.occurredAt
                return UUID.randomUUID()
            }
        }
    private val throttleKeys =
        object : LoginThrottleKeyPort {
            override fun keysOf(
                email: String,
                source: SourceAddress,
            ): LoginThrottleKeys = error("재설정은 접속 출처 집계를 다루지 않는다")

            override fun accountKeyOf(email: String) = email.toByteArray()
        }
    private val throttle =
        object : LoginThrottlePort {
            override suspend fun lock(keys: LoginThrottleKeys) = error("재설정은 로그인 잠금을 잡지 않는다")

            override suspend fun latestBlockEnd(
                keys: LoginThrottleKeys,
                now: Instant,
            ): Instant? = error("재설정은 차단을 확인하지 않는다")

            override suspend fun recordFailure(
                keys: LoginThrottleKeys,
                now: Instant,
            ) = error("재설정은 로그인 실패를 기록하지 않는다")

            override suspend fun clearAccount(accountKey: ByteArray) = Unit
        }
    private val service =
        AdminPasswordResetService(finder, accounts, resets, passwords, policy, throttleKeys, throttle, audit, transactions)
    private val acceptance = AdminInvitationAcceptanceService(finder, accounts, passwords, policy, audit, transactions)

    private suspend fun validate() = validation.validate(ValidateAdminLinkQuery(AdminLinkPurpose.PASSWORD_RESET, token.value))

    private suspend fun reset() = service.reset(ResetAdminPasswordCommand(token.value, "violet kettle orbits quietly"))

    @Test
    @DisplayName("만료 1마이크로초 전에는 사전 확인과 재설정 모두 된다")
    fun usableJustBeforeExpiry() =
        runTest {
            assertThat(validate().expiresAt).isEqualTo(expiresAt)
            reset()

            assertThat(resets.resetAt).containsExactly(lastUsable)
        }

    @Test
    @DisplayName("만료 시각과 정확히 같으면 사전 확인과 재설정 모두 LINK_INVALID다")
    fun unusableAtExpiry() =
        runTest {
            clock.now = expiresAt

            assertThat(runCatching { validate() }.exceptionOrNull()).isInstanceOf(LinkInvalidException::class.java)
            assertThat(runCatching { reset() }.exceptionOrNull()).isInstanceOf(LinkInvalidException::class.java)
            assertThat(resets.resetAt).isEmpty()
        }

    @Test
    @DisplayName("처음 확인할 때는 유효했어도 해시하는 사이 만료되면 재확인에서 LINK_INVALID이고 비밀번호를 바꾸지 않는다")
    fun expiresWhileHashing() =
        runTest {
            whileHashing = { clock.now = expiresAt }

            assertThat(runCatching { reset() }.exceptionOrNull()).isInstanceOf(LinkInvalidException::class.java)
            assertThat(resets.resetAt).isEmpty()
        }

    @Test
    @DisplayName("재설정은 잠근 뒤 만료를 판정한 시각으로 기록해, 판정 직후 만료 시각이 지나도 만료 뒤에 쓴 것으로 남지 않는다")
    fun resetRecordsCheckedTime() =
        runTest {
            whileHashing = { clock.afterNextRead = expiresAt }

            reset()

            assertThat(resets.resetAt).containsExactly(lastUsable)
            assertThat(auditedAt).containsExactly(lastUsable)
        }

    @Test
    @DisplayName("초대 수락도 잠근 뒤 만료를 판정한 시각으로 기록한다")
    fun acceptanceRecordsCheckedTime() =
        runTest {
            whileHashing = { clock.afterNextRead = expiresAt }

            acceptance.accept(AcceptAdminInvitationCommand(token.value, "violet kettle orbits quietly"))

            assertThat(accounts.acceptedAt).containsExactly(lastUsable)
            assertThat(auditedAt).containsExactly(lastUsable)
        }

    private class MovableClock(
        var now: Instant,
    ) : Clock() {
        /** 다음에 한 번 읽히고 나면 이 시각이 된다. */
        var afterNextRead: Instant? = null

        override fun instant(): Instant {
            val read = now
            afterNextRead?.let { now = it }
            afterNextRead = null
            return read
        }

        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = this
    }

    private inner class FakeResets : PasswordResetLinkPort {
        val resetAt = mutableListOf<Instant>()
        private val link =
            PasswordResetLinkState(
                tokenId = UUID.randomUUID(),
                adminId = UUID.randomUUID(),
                email = "admin@example.com",
                accountStatus = AdminAccountStatus.ACTIVE,
                expiresAt = expiresAt,
                consumedAt = null,
                revokedAt = null,
            )

        override suspend fun find(tokenHash: ByteArray) = link.takeIf { tokenHash.contentEquals(token.hash) }

        override suspend fun reset(
            adminId: UUID,
            tokenId: UUID,
            passwordHash: String,
            at: Instant,
        ): Int {
            resetAt += at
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

    private inner class FakeAccounts : AdminLinkPort {
        val acceptedAt = mutableListOf<Instant>()

        // 시스템이 발급해 발급자 확인이 없는 초대
        private val invitation =
            InvitationLinkState(
                tokenId = UUID.randomUUID(),
                adminId = UUID.randomUUID(),
                email = "invitee@example.com",
                accountStatus = AdminAccountStatus.INVITED,
                activatedAt = expiresAt.minusSeconds(86_400),
                expiresAt = expiresAt,
                consumedAt = null,
                revokedAt = null,
                issuedBy = null,
            )

        override suspend fun lockAccounts(adminIds: Set<UUID>) = Unit

        override suspend fun findInvitation(tokenHash: ByteArray) = invitation.takeIf { tokenHash.contentEquals(token.hash) }

        override suspend fun activeRolesOf(adminId: UUID): Set<AdminRole> = emptySet()

        override suspend fun acceptInvitation(
            adminId: UUID,
            tokenId: UUID,
            passwordHash: String,
            at: Instant,
        ): Int {
            acceptedAt += at
            return 0
        }
    }
}
