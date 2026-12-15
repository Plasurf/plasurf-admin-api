package com.plasurf.adminapi.auth.application.service

import com.plasurf.adminapi.auth.application.port.inbound.SignInAdminCommand
import com.plasurf.adminapi.auth.application.port.inbound.SignInAdminResult
import com.plasurf.adminapi.auth.application.port.inbound.SignInAdminUseCase
import com.plasurf.adminapi.auth.application.port.outbound.AdminSessionPort
import com.plasurf.adminapi.auth.application.port.outbound.LoadAdminAccountPort
import com.plasurf.adminapi.auth.application.port.outbound.LoadAdminCredentialPort
import com.plasurf.adminapi.auth.application.port.outbound.PasswordHashPort
import com.plasurf.adminapi.auth.domain.AdminAccountStatus
import com.plasurf.adminapi.auth.domain.AdminSession
import com.plasurf.adminapi.auth.domain.AdminSessionToken
import com.plasurf.adminapi.auth.domain.AuthenticatedAdmin
import com.plasurf.adminapi.auth.domain.InvalidCredentialsException
import com.plasurf.adminapi.shared.application.port.outbound.TransactionPort
import com.plasurf.adminapi.shared.domain.InputNormalization
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * 관리자 로그인. 근거: plasurf-docs design/api/admin.md "관리자 로그인", design/authentication.md "로그인 실패 제한"
 *
 * 순서: 이메일로 계정 조회 → Argon2id 검증 한 번(계정이 없어도) → 상태 확인 → 세션 생성.
 * 상태는 검증 뒤에 본다. 먼저 보면 `INVITED` 계정의 응답이 검증 시간만큼 빨라 계정 존재가 드러난다.
 * 실패 예외는 트랜잭션이 끝난 뒤 던진다. 로그인 실패 제한이 같은 트랜잭션에 실패를 기록할 때 롤백되지 않게 하려는 것이다.
 */
@Service
class AdminSignInService(
    private val credentials: LoadAdminCredentialPort,
    private val accounts: LoadAdminAccountPort,
    private val sessions: AdminSessionPort,
    private val passwords: PasswordHashPort,
    private val transactions: TransactionPort,
    private val clock: Clock,
) : SignInAdminUseCase {
    override suspend fun signIn(command: SignInAdminCommand): SignInAdminResult =
        transactions.inTransaction { attempt(command) } ?: throw InvalidCredentialsException()

    /** @return 실패면 `null` */
    private suspend fun attempt(command: SignInAdminCommand): SignInAdminResult? {
        val credential = credentials.loadByEmail(command.email)
        val matched = passwords.matches(InputNormalization.password(command.password), credential?.passwordHash)
        if (!matched || credential == null || credential.status != AdminAccountStatus.ACTIVE) return null
        val account = accounts.loadWithCurrentRoles(credential.adminId) ?: return null
        // 시각은 검증 뒤에 읽는다. 검증에 걸린 시간만큼 세션 시작이 늦어지지 않게 한다.
        val now = Instant.now(clock).truncatedTo(ChronoUnit.MICROS)
        val session = AdminSession.startedAt(UUID.randomUUID(), account.id, now)
        val token = AdminSessionToken.generate()
        sessions.create(session, token.hash)
        return SignInAdminResult(
            sessionToken = token.value,
            admin =
                AuthenticatedAdmin(
                    sessionId = session.id,
                    adminId = account.id,
                    email = account.email,
                    roles = account.roles,
                    expiresAt = session.effectiveExpiresAt,
                ),
        )
    }
}
