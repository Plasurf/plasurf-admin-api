package com.plasurf.adminapi.auth.application.service

import com.plasurf.adminapi.auth.application.port.inbound.SignInAdminCommand
import com.plasurf.adminapi.auth.application.port.outbound.AdminSessionPort
import com.plasurf.adminapi.auth.application.port.outbound.LoadAdminAccountPort
import com.plasurf.adminapi.auth.application.port.outbound.LoadAdminCredentialPort
import com.plasurf.adminapi.auth.application.port.outbound.LoginMetricsPort
import com.plasurf.adminapi.auth.application.port.outbound.LoginThrottleKeyPort
import com.plasurf.adminapi.auth.application.port.outbound.LoginThrottlePort
import com.plasurf.adminapi.auth.application.port.outbound.PasswordHashPort
import com.plasurf.adminapi.auth.domain.AdminAccount
import com.plasurf.adminapi.auth.domain.AdminAccountStatus
import com.plasurf.adminapi.auth.domain.AdminCredential
import com.plasurf.adminapi.auth.domain.AdminSession
import com.plasurf.adminapi.auth.domain.AdminSessionToken
import com.plasurf.adminapi.auth.domain.InvalidCredentialsException
import com.plasurf.adminapi.auth.domain.LoginConcurrencyLimit
import com.plasurf.adminapi.auth.domain.LoginRateLimitedException
import com.plasurf.adminapi.auth.domain.LoginThrottleKeys
import com.plasurf.adminapi.auth.domain.LoginThrottleScope
import com.plasurf.adminapi.auth.domain.SourceAddress
import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.shared.persistence.TransactionPort
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

// plasurf-docs design/api/admin.md "관리자 로그인", design/authentication.md "로그인 실패 제한"
class AdminSignInServiceTest {
    private val now = Instant.parse("2026-12-15T03:00:00.123456Z")
    private val adminId = UUID.randomUUID()
    private val credential = AdminCredential(adminId, "stored-hash", AdminAccountStatus.ACTIVE)
    private val account = AdminAccount(adminId, "admin@example.com", AdminAccountStatus.ACTIVE, setOf(AdminRole.SUPERADMIN))

    private val credentials = FakeCredentials()
    private val accounts = FakeAccounts()
    private val sessions = FakeSessions()
    private val passwords = FakePasswords()
    private val transactions = CountingTransactions()
    private val throttle = FakeThrottle()

    /** 지표로 센 대상과, 셀 때 트랜잭션이 열려 있었는지. */
    private val blocked = mutableListOf<Pair<LoginThrottleScope, Boolean>>()
    private val service =
        AdminSignInService(
            credentials,
            accounts,
            sessions,
            passwords,
            FakeKeys(),
            throttle,
            object : LoginMetricsPort {
                override fun blocked(scope: LoginThrottleScope) {
                    blocked += scope to transactions.open
                }
            },
            LoginConcurrencyLimiter(LoginConcurrencyLimit(maxConcurrent = 1, maxWait = Duration.ofSeconds(1))),
            transactions,
            Clock.fixed(now, ZoneOffset.UTC),
        )
    private val source = SourceAddress.resolve(emptyList(), "198.51.100.7")

    private fun command(
        email: String = "admin@example.com",
        password: String = PASSWORD,
    ) = SignInAdminCommand(email, password, source)

    @Test
    @DisplayName("맞는 비밀번호면 지금부터 유휴 30분·절대 8시간인 세션을 만들고, 저장한 해시와 맞는 토큰 원문을 돌려준다")
    fun signInCreatesSession() =
        runTest {
            credentials.stored = credential
            accounts.stored = account

            val result = service.signIn(command())

            val (session, hash) = sessions.created!!
            assertThat(session.adminId).isEqualTo(adminId)
            assertThat(session.lastSeenAt).isEqualTo(now)
            assertThat(session.idleExpiresAt).isEqualTo(now.plus(Duration.ofMinutes(30)))
            assertThat(session.expiresAt).isEqualTo(now.plus(Duration.ofHours(8)))
            assertThat(hash).isEqualTo(AdminSessionToken.hashOf(result.sessionToken))
            assertThat(result.admin.sessionId).isEqualTo(session.id)
            assertThat(result.admin.roles).containsExactly(AdminRole.SUPERADMIN)
            assertThat(result.admin.expiresAt).isEqualTo(now.plus(Duration.ofMinutes(30)))
            assertThat(transactions.count).isEqualTo(1)
            assertThat(throttle.events).containsExactly("lock", "check", "clearAccount")
        }

    @Test
    @DisplayName("등록되지 않은 이메일도 비밀번호 검증을 한 번 하고 같은 INVALID_CREDENTIALS로 실패한다")
    fun unknownEmailStillVerifiesOnce() =
        runTest {
            val failure = runCatching { service.signIn(command(email = "nobody@example.com")) }.exceptionOrNull()

            assertThat(failure).isInstanceOf(InvalidCredentialsException::class.java)
            assertThat(passwords.calls).containsExactly(PASSWORD to null)
            assertThat(sessions.created).isNull()
            assertThat(throttle.events).containsExactly("lock", "check", "recordFailure")
        }

    @Test
    @DisplayName("ACTIVE가 아닌 계정은 비밀번호가 맞아도 검증을 마친 뒤 실패하고 세션을 만들지 않는다")
    fun inactiveAccountFailsAfterVerification() =
        runTest {
            credentials.stored = credential.copy(status = AdminAccountStatus.INVITED)
            accounts.stored = account

            val failure = runCatching { service.signIn(command()) }.exceptionOrNull()

            assertThat(failure).isInstanceOf(InvalidCredentialsException::class.java)
            assertThat(passwords.calls).containsExactly(PASSWORD to "stored-hash")
            assertThat(sessions.created).isNull()
            assertThat(throttle.events).containsExactly("lock", "check", "recordFailure")
        }

    @Test
    @DisplayName("틀린 비밀번호는 INVALID_CREDENTIALS이고 세션을 만들지 않는다")
    fun wrongPasswordFails() =
        runTest {
            credentials.stored = credential
            accounts.stored = account

            val failure = runCatching { service.signIn(command(password = "wrong")) }.exceptionOrNull()

            assertThat(failure).isInstanceOf(InvalidCredentialsException::class.java)
            assertThat(sessions.created).isNull()
        }

    @Test
    @DisplayName("검증하는 사이 비밀번호가 재설정됐으면 옛 비밀번호가 맞았어도 실패하고 세션을 만들지 않는다")
    fun passwordChangedDuringVerificationFails() =
        runTest {
            credentials.stored = credential
            credentials.changedMeanwhile = true
            accounts.stored = account

            val failure = runCatching { service.signIn(command()) }.exceptionOrNull()

            assertThat(failure).isInstanceOf(InvalidCredentialsException::class.java)
            assertThat(sessions.created).isNull()
            assertThat(throttle.events).containsExactly("lock", "check", "recordFailure")
        }

    @Test
    @DisplayName("비밀번호는 NFC로 정규화하고 앞뒤 공백은 그대로 둔 값으로 검증한다")
    fun passwordIsNfcNormalized() =
        runTest {
            val decomposed = " café password "

            runCatching { service.signIn(command(password = decomposed)) }

            assertThat(passwords.calls.single().first).isEqualTo(" café password ")
        }

    @Test
    @DisplayName("이메일이나 출처가 차단 중이면 비밀번호를 검증하지 않고 차단 종료까지 남은 시간의 LOGIN_RATE_LIMITED로 끝내며 실패로 세지 않는다")
    fun blockedAttemptSkipsVerification() =
        runTest {
            credentials.stored = credential
            accounts.stored = account
            throttle.blockEnd = now.plusSeconds(90)

            val failure = runCatching { service.signIn(command()) }.exceptionOrNull()

            assertThat(failure).isInstanceOf(LoginRateLimitedException::class.java)
            assertThat((failure as LoginRateLimitedException).retryAfter).isEqualTo(Duration.ofSeconds(90))
            assertThat(passwords.calls).isEmpty()
            assertThat(throttle.events).containsExactly("lock", "check")
            assertThat(blocked).isEmpty()
        }

    // plasurf-docs infrastructure/operations.md "앱에서 보내는 지표"
    @Test
    @DisplayName("실패로 새 차단이 시작된 대상만, 실패 기록이 커밋된 뒤에 한 번씩 센다")
    fun countsNewBlocksAfterCommit() =
        runTest {
            runCatching { service.signIn(command(password = "wrong")) }
            assertThat(blocked).isEmpty()

            throttle.newlyBlocked = setOf(LoginThrottleScope.ACCOUNT, LoginThrottleScope.SOURCE)
            val failure = runCatching { service.signIn(command(password = "wrong")) }.exceptionOrNull()

            assertThat(failure).isInstanceOf(InvalidCredentialsException::class.java)
            assertThat(blocked).containsExactly(LoginThrottleScope.ACCOUNT to false, LoginThrottleScope.SOURCE to false)
        }

    private class FakeCredentials : LoadAdminCredentialPort {
        var stored: AdminCredential? = null

        var changedMeanwhile = false

        override suspend fun loadByEmail(email: String): AdminCredential? = stored?.takeIf { email == "admin@example.com" }

        override suspend fun lockUnchanged(credential: AdminCredential): Boolean = credential == stored && !changedMeanwhile
    }

    private class FakeAccounts : LoadAdminAccountPort {
        var stored: AdminAccount? = null

        override suspend fun loadWithCurrentRoles(adminId: UUID): AdminAccount? = stored?.takeIf { it.id == adminId }
    }

    private class FakeSessions : AdminSessionPort {
        var created: Pair<AdminSession, ByteArray>? = null

        override suspend fun create(
            session: AdminSession,
            tokenHash: ByteArray,
        ) {
            created = session to tokenHash
        }

        override suspend fun loadByTokenHash(tokenHash: ByteArray): AdminSession? = error("로그인은 세션을 조회하지 않는다")

        override suspend fun touch(
            session: AdminSession,
            now: Instant,
        ): Boolean = error("로그인은 세션을 갱신하지 않는다")

        override suspend fun revoke(
            sessionId: UUID,
            now: Instant,
        ) = error("로그인은 세션을 폐기하지 않는다")
    }

    /** "stored-hash"는 [PASSWORD]와만 일치한다. */
    private class FakePasswords : PasswordHashPort {
        val calls = mutableListOf<Pair<String, String?>>()

        override suspend fun hash(password: String): String = error("로그인은 해시를 만들지 않는다")

        override suspend fun matches(
            password: String,
            encoded: String?,
        ): Boolean {
            calls += password to encoded
            return encoded == "stored-hash" && password == PASSWORD
        }
    }

    private class FakeKeys : LoginThrottleKeyPort {
        override fun keysOf(
            email: String,
            source: SourceAddress,
        ) = LoginThrottleKeys(accountKeyOf(email), source.value.toByteArray())

        override fun accountKeyOf(email: String) = email.toByteArray()
    }

    /** 호출 순서를 기록한다. 잠금 → 차단 확인 → 기록이나 초기화 순서여야 한다. */
    private class FakeThrottle : LoginThrottlePort {
        val events = mutableListOf<String>()
        var blockEnd: Instant? = null
        var newlyBlocked = emptySet<LoginThrottleScope>()

        override suspend fun lock(keys: LoginThrottleKeys) {
            events += "lock"
        }

        override suspend fun latestBlockEnd(
            keys: LoginThrottleKeys,
            now: Instant,
        ): Instant? {
            events += "check"
            return blockEnd
        }

        override suspend fun recordFailure(
            keys: LoginThrottleKeys,
            now: Instant,
        ): Set<LoginThrottleScope> {
            events += "recordFailure"
            return newlyBlocked
        }

        override suspend fun clearAccount(accountKey: ByteArray) {
            events += "clearAccount"
        }
    }

    private class CountingTransactions : TransactionPort {
        var count = 0
        var open = false

        override suspend fun <T> inTransaction(block: suspend () -> T): T {
            count++
            open = true
            return try {
                block()
            } finally {
                open = false
            }
        }
    }

    private companion object {
        const val PASSWORD = "correct horse battery staple"
    }
}
