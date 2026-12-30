package com.plasurf.adminapi.auth.application.service

import com.plasurf.adminapi.auth.application.port.inbound.SignInAdminCommand
import com.plasurf.adminapi.auth.application.port.inbound.SignInAdminResult
import com.plasurf.adminapi.auth.application.port.inbound.SignInAdminUseCase
import com.plasurf.adminapi.auth.application.port.outbound.AdminSessionPort
import com.plasurf.adminapi.auth.application.port.outbound.LoadAdminAccountPort
import com.plasurf.adminapi.auth.application.port.outbound.LoadAdminCredentialPort
import com.plasurf.adminapi.auth.application.port.outbound.LoginMetricsPort
import com.plasurf.adminapi.auth.application.port.outbound.LoginThrottleKeyPort
import com.plasurf.adminapi.auth.application.port.outbound.LoginThrottlePort
import com.plasurf.adminapi.auth.application.port.outbound.PasswordHashPort
import com.plasurf.adminapi.auth.domain.AdminAccountStatus
import com.plasurf.adminapi.auth.domain.AdminSession
import com.plasurf.adminapi.auth.domain.AdminSessionToken
import com.plasurf.adminapi.auth.domain.InvalidCredentialsException
import com.plasurf.adminapi.auth.domain.LoginRateLimitedException
import com.plasurf.adminapi.auth.domain.LoginThrottleKeys
import com.plasurf.adminapi.auth.domain.LoginThrottleScope
import com.plasurf.adminapi.shared.auth.AuthenticatedAdmin
import com.plasurf.adminapi.shared.input.InputNormalization
import com.plasurf.adminapi.shared.persistence.TransactionPort
import com.plasurf.adminapi.shared.time.nowInMicros
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.util.UUID

/**
 * 관리자 로그인. 근거: plasurf-docs design/api/admin.md "관리자 로그인", design/authentication.md "로그인 실패 제한"
 *
 * 순서: 동시 로그인 자리 → (트랜잭션) 이메일·출처 잠금 → 차단 확인 → 계정 조회와 Argon2id 검증 한 번(계정이 없어도)
 * → 실패면 두 대상에 기록, 성공이면 `ACCOUNT` 집계 삭제와 세션 생성.
 * - 같은 이메일·출처의 시도는 앞 시도가 커밋된 뒤 차단을 확인하므로, 동시에 와도 검증은 차단 기준 횟수까지만 일어난다.
 * - 계정 상태는 검증 뒤에 본다. 먼저 보면 `INVITED` 계정의 응답이 검증 시간만큼 빨라 계정 존재가 드러난다.
 * - 검증이 끝나면 계정 행을 잠그고 비밀번호가 그대로인지 다시 본다. 그사이 재설정됐으면 옛 비밀번호라 실패다.
 * - 401은 트랜잭션이 커밋된 뒤에 던진다. 안에서 던지면 실패 기록도 롤백된다. 차단(429)은 아무것도 쓰지 않아 안에서 던진다.
 * - 대가: 잠금을 쥔 채 검증하므로 그동안 DB 연결을 붙잡는다. 그래서 트랜잭션을 열기 전에 동시 로그인 수를 제한한다.
 */
@Service
class AdminSignInService(
    private val credentials: LoadAdminCredentialPort,
    private val accounts: LoadAdminAccountPort,
    private val sessions: AdminSessionPort,
    private val passwords: PasswordHashPort,
    private val throttleKeys: LoginThrottleKeyPort,
    private val throttle: LoginThrottlePort,
    private val metrics: LoginMetricsPort,
    private val concurrency: LoginConcurrencyLimiter,
    private val transactions: TransactionPort,
    private val clock: Clock,
) : SignInAdminUseCase {
    override suspend fun signIn(command: SignInAdminCommand): SignInAdminResult {
        val keys = throttleKeys.keysOf(command.email, command.source)
        return when (val attempt = concurrency.withPermit { transactions.inTransaction { attempt(command, keys) } }) {
            is Attempt.Succeeded -> {
                attempt.result
            }

            is Attempt.Failed -> {
                attempt.newlyBlocked.forEach(metrics::blocked)
                throw InvalidCredentialsException()
            }
        }
    }

    /** 실패 기록은 이 트랜잭션과 함께 커밋되므로, 실패를 예외가 아니라 결과로 돌려준다. */
    private suspend fun attempt(
        command: SignInAdminCommand,
        keys: LoginThrottleKeys,
    ): Attempt {
        throttle.lock(keys)
        // 시각은 잠금을 얻은 뒤에 읽는다. 앞 시도를 기다린 시간만큼 늦을 수 있어서다.
        // PostgreSQL timestamptz는 마이크로초까지 저장한다. 응답의 expiresAt과 저장값이 어긋나지 않게 자른다.
        val now = clock.nowInMicros()
        throttle.latestBlockEnd(keys, now)?.let { end -> throw LoginRateLimitedException(Duration.between(now, end)) }

        val credential = credentials.loadByEmail(command.email)
        val matched = passwords.matches(InputNormalization.password(command.password), credential?.passwordHash)
        val account =
            credential
                ?.takeIf { matched && it.status == AdminAccountStatus.ACTIVE }
                ?.takeIf { credentials.lockUnchanged(it) }
                ?.let { accounts.loadWithCurrentRoles(it.adminId) }
        if (account == null) {
            return Attempt.Failed(newlyBlocked = throttle.recordFailure(keys, now))
        }

        throttle.clearAccount(keys.account)
        val session = AdminSession.startedAt(UUID.randomUUID(), account.id, now)
        val token = AdminSessionToken.generate()
        sessions.create(session, token.hash)
        return Attempt.Succeeded(
            SignInAdminResult(
                sessionToken = token.value,
                admin =
                    AuthenticatedAdmin(
                        sessionId = session.id,
                        adminId = account.id,
                        email = account.email,
                        roles = account.roles,
                        expiresAt = session.effectiveExpiresAt,
                    ),
            ),
        )
    }

    private sealed interface Attempt {
        class Succeeded(
            val result: SignInAdminResult,
        ) : Attempt

        /** @property newlyBlocked 이 실패로 새 차단이 시작된 대상. 커밋된 뒤에 지표로 센다 */
        class Failed(
            val newlyBlocked: Set<LoginThrottleScope>,
        ) : Attempt
    }
}
