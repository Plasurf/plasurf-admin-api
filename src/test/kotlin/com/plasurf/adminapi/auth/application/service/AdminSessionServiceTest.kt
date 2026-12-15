package com.plasurf.adminapi.auth.application.service

import com.plasurf.adminapi.auth.application.port.outbound.AdminSessionPort
import com.plasurf.adminapi.auth.application.port.outbound.LoadAdminAccountPort
import com.plasurf.adminapi.auth.domain.AdminAccount
import com.plasurf.adminapi.auth.domain.AdminAccountStatus
import com.plasurf.adminapi.auth.domain.AdminRole
import com.plasurf.adminapi.auth.domain.AdminSession
import com.plasurf.adminapi.auth.domain.AdminSessionToken
import com.plasurf.adminapi.shared.application.port.outbound.TransactionPort
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

// plasurf-docs design/authentication.md "관리자 인증과 접근 복구"
class AdminSessionServiceTest {
    private val now = Instant.parse("2026-12-15T03:00:00.123456Z")
    private val token = "t".repeat(43)
    private val adminId = UUID.randomUUID()
    private val session =
        AdminSession(
            id = UUID.randomUUID(),
            adminId = adminId,
            lastSeenAt = now.minus(Duration.ofMinutes(10)),
            idleExpiresAt = now.plus(Duration.ofMinutes(20)),
            expiresAt = now.plus(Duration.ofHours(5)),
            revokedAt = null,
        )
    private val account = AdminAccount(adminId, "admin@example.com", AdminAccountStatus.ACTIVE, setOf(AdminRole.SUPERADMIN))

    private val sessions = FakeSessions()
    private val accounts = FakeAccounts()
    private val transactions = CountingTransactions()

    private fun service(at: Instant = now) = AdminSessionService(sessions, accounts, transactions, Clock.fixed(at, ZoneOffset.UTC))

    @Test
    @DisplayName("유효한 세션이면 계정·현재 역할과 갱신된 만료 시각을 돌려주고 유휴 만료를 한 트랜잭션에서 늦춘다")
    fun authenticatesAndTouchesSession() =
        runTest {
            sessions.stored = session
            accounts.stored = account

            val admin = service().authenticate(token)

            assertThat(admin).isNotNull
            assertThat(admin!!.sessionId).isEqualTo(session.id)
            assertThat(admin.adminId).isEqualTo(adminId)
            assertThat(admin.email).isEqualTo("admin@example.com")
            assertThat(admin.roles).containsExactly(AdminRole.SUPERADMIN)
            assertThat(admin.expiresAt).isEqualTo(now.plus(Duration.ofMinutes(30)))
            assertThat(sessions.touched?.lastSeenAt).isEqualTo(now)
            assertThat(sessions.lookedUpHash).isEqualTo(AdminSessionToken.hashOf(token))
            assertThat(transactions.count).isEqualTo(1)
        }

    @Test
    @DisplayName("유휴 만료 시각이 된 세션은 거절하고 갱신하지 않는다")
    fun rejectsAtIdleExpiry() =
        runTest {
            sessions.stored = session
            accounts.stored = account

            assertThat(service(at = session.idleExpiresAt).authenticate(token)).isNull()
            assertThat(sessions.touched).isNull()
        }

    @Test
    @DisplayName("절대 만료가 유휴 만료보다 먼저 오면 응답 만료 시각은 절대 만료다")
    fun expiresAtIsCappedByAbsoluteExpiry() =
        runTest {
            sessions.stored = session.copy(expiresAt = now.plus(Duration.ofMinutes(5)))
            accounts.stored = account

            assertThat(service().authenticate(token)?.expiresAt).isEqualTo(now.plus(Duration.ofMinutes(5)))
        }

    @Test
    @DisplayName("계정이 ACTIVE가 아니면 거절하고 세션을 갱신하지 않는다")
    fun rejectsInactiveAccount() =
        runTest {
            sessions.stored = session
            accounts.stored = account.copy(status = AdminAccountStatus.INVITED)

            assertThat(service().authenticate(token)).isNull()
            assertThat(sessions.touched).isNull()
        }

    @Test
    @DisplayName("읽은 뒤 다른 요청이 폐기해 갱신되지 않으면 거절한다")
    fun rejectsWhenTouchLosesRace() =
        runTest {
            sessions.stored = session
            sessions.touchSucceeds = false
            accounts.stored = account

            assertThat(service().authenticate(token)).isNull()
        }

    @Test
    @DisplayName("형식이 맞지 않는 토큰은 저장소를 조회하지 않고 거절한다")
    fun rejectsMalformedTokenWithoutLookup() =
        runTest {
            sessions.stored = session

            assertThat(service().authenticate("not-a-token")).isNull()
            assertThat(sessions.lookedUpHash).isNull()
            assertThat(transactions.count).isZero()
        }

    @Test
    @DisplayName("로그아웃은 현재 시각으로 세션을 폐기한다")
    fun signOutRevokesWithCurrentTime() =
        runTest {
            service().signOut(session.id)

            assertThat(sessions.revoked).isEqualTo(session.id to now)
        }

    private class FakeSessions : AdminSessionPort {
        var stored: AdminSession? = null
        var touchSucceeds = true
        var lookedUpHash: ByteArray? = null
        var touched: AdminSession? = null
        var revoked: Pair<UUID, Instant>? = null

        override suspend fun create(
            session: AdminSession,
            tokenHash: ByteArray,
        ) = error("세션 확인은 세션을 만들지 않는다")

        override suspend fun loadByTokenHash(tokenHash: ByteArray): AdminSession? {
            lookedUpHash = tokenHash
            return stored
        }

        override suspend fun touch(
            session: AdminSession,
            now: Instant,
        ): Boolean {
            if (touchSucceeds) touched = session
            return touchSucceeds
        }

        override suspend fun revoke(
            sessionId: UUID,
            now: Instant,
        ) {
            revoked = sessionId to now
        }
    }

    private class FakeAccounts : LoadAdminAccountPort {
        var stored: AdminAccount? = null

        override suspend fun loadWithCurrentRoles(adminId: UUID): AdminAccount? = stored?.takeIf { it.id == adminId }
    }

    private class CountingTransactions : TransactionPort {
        var count = 0

        override suspend fun <T> inTransaction(block: suspend () -> T): T {
            count++
            return block()
        }
    }
}
