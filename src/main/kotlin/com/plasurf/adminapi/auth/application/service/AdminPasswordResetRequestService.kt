package com.plasurf.adminapi.auth.application.service

import com.plasurf.adminapi.auth.application.port.inbound.RequestAdminPasswordResetCommand
import com.plasurf.adminapi.auth.application.port.inbound.RequestAdminPasswordResetUseCase
import com.plasurf.adminapi.auth.application.port.outbound.PasswordResetRequestKeyPort
import com.plasurf.adminapi.auth.application.port.outbound.PasswordResetRequestLogPort
import com.plasurf.adminapi.auth.domain.PasswordResetRateLimitedException
import com.plasurf.adminapi.auth.domain.PasswordResetRequestKeys
import com.plasurf.adminapi.auth.domain.PasswordResetRequestLimits
import com.plasurf.adminapi.auth.domain.PasswordResetRequestScope
import com.plasurf.adminapi.shared.mail.MailMetricsPort
import com.plasurf.adminapi.shared.mail.MailPurpose
import com.plasurf.adminapi.shared.persistence.TransactionPort
import com.plasurf.adminapi.shared.time.nowInMicros
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * 관리자 비밀번호 재설정 요청. 근거: plasurf-docs design/api/admin.md "관리자 비밀번호 재설정 요청",
 * design/authentication.md "비밀번호 재설정 요청 한도"
 *
 * 한 트랜잭션에서 출처 잠금 → 검사 → 기록, 이메일 잠금 → 검사 → 기록을 한 뒤, 커밋하고 나서 발송을 백그라운드에 맡긴다.
 * - 이메일 한도를 넘어도 출처 기록은 커밋한다. 그래서 그 경우는 예외가 아니라 결과로 알린다.
 * - 두 한도 가운데 어느 쪽을 넘어도 발송하지 않은 것으로 한 번 센다(plasurf-docs infrastructure/operations.md "앱에서 보내는 지표").
 * - 계정 조회와 발송을 응답 전에 하면 걸린 시간으로 계정 존재가 드러난다. [AdminPasswordResetMailer]에 맡기고 기다리지 않는다.
 */
@Service
class AdminPasswordResetRequestService(
    private val keys: PasswordResetRequestKeyPort,
    private val requests: PasswordResetRequestLogPort,
    private val mailer: AdminPasswordResetMailer,
    private val mailMetrics: MailMetricsPort,
    private val transactions: TransactionPort,
    private val clock: Clock,
) : RequestAdminPasswordResetUseCase {
    override suspend fun request(command: RequestAdminPasswordResetCommand) {
        val scopeKeys = keys.keysOf(command.email, command.source)
        val withinEmailLimit =
            try {
                transactions.inTransaction {
                    requests.lock(PasswordResetRequestScope.SOURCE, scopeKeys.source)
                    // 잠금을 기다린 만큼 늦을 수 있어 잠근 뒤에 읽는다. 두 범위의 검사와 기록에 같은 시각을 쓴다.
                    val now = clock.nowInMicros()
                    recordIfAllowed(PasswordResetRequestScope.SOURCE, scopeKeys, now)?.let { throw PasswordResetRateLimitedException(it) }
                    requests.lock(PasswordResetRequestScope.EMAIL, scopeKeys.email)
                    recordIfAllowed(PasswordResetRequestScope.EMAIL, scopeKeys, now) == null
                }
            } catch (e: PasswordResetRateLimitedException) {
                mailMetrics.rateLimited(MailPurpose.PASSWORD_RESET)
                throw e
            }
        if (withinEmailLimit) mailer.enqueue(command.email) else mailMetrics.rateLimited(MailPurpose.PASSWORD_RESET)
    }

    /** 한도 안이면 기록하고 `null`, 넘었으면 기록하지 않고 다시 시도할 수 있을 때까지 남은 시간. */
    private suspend fun recordIfAllowed(
        scope: PasswordResetRequestScope,
        scopeKeys: PasswordResetRequestKeys,
        now: Instant,
    ): Duration? {
        val key = scopeKeys.of(scope)
        val retryAfter = PasswordResetRequestLimits.retryAfter(scope, requests.countedAt(scope, key, now), now)
        if (retryAfter == null) requests.record(scope, key, now)
        return retryAfter
    }
}
