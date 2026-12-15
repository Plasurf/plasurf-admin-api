package com.plasurf.adminapi.auth.application.service

import com.plasurf.adminapi.auth.application.port.inbound.SignInAdminCommand
import com.plasurf.adminapi.auth.application.port.outbound.AdminSessionPort
import com.plasurf.adminapi.auth.application.port.outbound.LoadAdminAccountPort
import com.plasurf.adminapi.auth.application.port.outbound.LoadAdminCredentialPort
import com.plasurf.adminapi.auth.application.port.outbound.PasswordHashPort
import com.plasurf.adminapi.auth.domain.AdminAccount
import com.plasurf.adminapi.auth.domain.AdminAccountStatus
import com.plasurf.adminapi.auth.domain.AdminCredential
import com.plasurf.adminapi.auth.domain.AdminRole
import com.plasurf.adminapi.auth.domain.AdminSession
import com.plasurf.adminapi.auth.domain.AdminSessionToken
import com.plasurf.adminapi.auth.domain.InvalidCredentialsException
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
    private val service =
        AdminSignInService(credentials, accounts, sessions, passwords, transactions, Clock.fixed(now, ZoneOffset.UTC))

    @Test
    @DisplayName("맞는 비밀번호면 지금부터 유휴 30분·절대 8시간인 세션을 만들고, 저장한 해시와 맞는 토큰 원문을 돌려준다")
    fun signInCreatesSession() =
        runTest {
            credentials.stored = credential
            accounts.stored = account

            val result = service.signIn(SignInAdminCommand("admin@example.com", PASSWORD))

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
        }

    @Test
    @DisplayName("등록되지 않은 이메일도 비밀번호 검증을 한 번 하고 같은 INVALID_CREDENTIALS로 실패한다")
    fun unknownEmailStillVerifiesOnce() =
        runTest {
            val failure = runCatching { service.signIn(SignInAdminCommand("nobody@example.com", PASSWORD)) }.exceptionOrNull()

            assertThat(failure).isInstanceOf(InvalidCredentialsException::class.java)
            assertThat(passwords.calls).containsExactly(PASSWORD to null)
            assertThat(sessions.created).isNull()
        }

    @Test
    @DisplayName("ACTIVE가 아닌 계정은 비밀번호가 맞아도 검증을 마친 뒤 실패하고 세션을 만들지 않는다")
    fun inactiveAccountFailsAfterVerification() =
        runTest {
            credentials.stored = credential.copy(status = AdminAccountStatus.INVITED)
            accounts.stored = account

            val failure = runCatching { service.signIn(SignInAdminCommand("admin@example.com", PASSWORD)) }.exceptionOrNull()

            assertThat(failure).isInstanceOf(InvalidCredentialsException::class.java)
            assertThat(passwords.calls).containsExactly(PASSWORD to "stored-hash")
            assertThat(sessions.created).isNull()
        }

    @Test
    @DisplayName("틀린 비밀번호는 INVALID_CREDENTIALS이고 세션을 만들지 않는다")
    fun wrongPasswordFails() =
        runTest {
            credentials.stored = credential
            accounts.stored = account

            val failure = runCatching { service.signIn(SignInAdminCommand("admin@example.com", "wrong")) }.exceptionOrNull()

            assertThat(failure).isInstanceOf(InvalidCredentialsException::class.java)
            assertThat(sessions.created).isNull()
        }

    @Test
    @DisplayName("비밀번호는 NFC로 정규화하고 앞뒤 공백은 그대로 둔 값으로 검증한다")
    fun passwordIsNfcNormalized() =
        runTest {
            val decomposed = " café password "

            runCatching { service.signIn(SignInAdminCommand("admin@example.com", decomposed)) }

            assertThat(passwords.calls.single().first).isEqualTo(" café password ")
        }

    private class FakeCredentials : LoadAdminCredentialPort {
        var stored: AdminCredential? = null

        override suspend fun loadByEmail(email: String): AdminCredential? = stored?.takeIf { email == "admin@example.com" }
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

    private class CountingTransactions : TransactionPort {
        var count = 0

        override suspend fun <T> inTransaction(block: suspend () -> T): T {
            count++
            return block()
        }
    }

    private companion object {
        const val PASSWORD = "correct horse battery staple"
    }
}
