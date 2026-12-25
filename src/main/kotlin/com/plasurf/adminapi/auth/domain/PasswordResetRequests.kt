package com.plasurf.adminapi.auth.domain

import com.plasurf.adminapi.shared.error.DomainException
import com.plasurf.adminapi.shared.error.ErrorKind
import java.time.Duration
import java.time.Instant

/** 재설정 요청 집계 범위(`password_reset_requests.scope_type`)와 60분 한도. 잠금과 검사는 늘 이 순서(SOURCE → EMAIL)다. */
enum class PasswordResetRequestScope(
    val limit: Int,
) {
    /** 접속 출처 IP. 넘으면 `429` */
    SOURCE(10),

    /** 정규화한 대상 이메일. 넘으면 발송만 생략한다 */
    EMAIL(3),
}

/** 집계 행의 키. 접속 출처와 정규화 이메일의 HMAC이며 원문은 들고 다니지 않는다. */
class PasswordResetRequestKeys(
    val source: ByteArray,
    val email: ByteArray,
) {
    fun of(scope: PasswordResetRequestScope): ByteArray =
        when (scope) {
            PasswordResetRequestScope.SOURCE -> source
            PasswordResetRequestScope.EMAIL -> email
        }

    override fun toString(): String = "PasswordResetRequestKeys(<hidden>)"
}

/** 관리자 비밀번호 재설정 요청 한도. 근거: plasurf-docs design/authentication.md "비밀번호 재설정 요청 한도" */
object PasswordResetRequestLimits {
    /** 스키마의 `expires_at = requested_at + 60분` 제약과 같은 값이다. */
    val WINDOW: Duration = Duration.ofMinutes(60)

    /**
     * 한도를 넘었으면 가장 오래된 요청이 구간에서 빠질 때까지 남은 시간, 아니면 `null`.
     *
     * @param counted 직전 60분 안에 [scope]에 기록된 요청 시각
     */
    fun retryAfter(
        scope: PasswordResetRequestScope,
        counted: List<Instant>,
        now: Instant,
    ): Duration? = if (counted.size < scope.limit) null else Duration.between(now, counted.min().plus(WINDOW))
}

/**
 * 접속 출처의 재설정 요청 한도를 넘었다. [retryAfter]는 `Retry-After`(초 올림)로 나간다.
 * 근거: plasurf-docs design/api/admin.md "관리자 비밀번호 재설정 요청". 문구는 계약에 없어 로그인 제한 문구에 맞췄다.
 */
class PasswordResetRateLimitedException(
    retryAfter: Duration,
) : DomainException(
        kind = ErrorKind.RATE_LIMITED,
        code = "PASSWORD_RESET_RATE_LIMITED",
        clientMessage = "비밀번호 재설정 요청이 너무 많습니다. 잠시 후 다시 시도해 주세요.",
        retryAfter = retryAfter,
    )
