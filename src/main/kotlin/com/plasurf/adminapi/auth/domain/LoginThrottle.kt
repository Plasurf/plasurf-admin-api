package com.plasurf.adminapi.auth.domain

import com.plasurf.adminapi.shared.domain.DomainException
import com.plasurf.adminapi.shared.domain.ErrorKind
import java.time.Duration

/** 로그인 실패 집계 대상(`login_throttles.scope_type`). 잠금과 기록은 늘 이 순서(ACCOUNT → SOURCE)로 한다. */
enum class LoginThrottleScope {
    /** 정규화한 로그인 이메일 */
    ACCOUNT,

    /** 접속 출처 IP */
    SOURCE,
}

/**
 * 한 집계 대상의 차단 기준. [window] 안에 [threshold]회 실패하면 [firstWait] × 2^(반복 차단 단계)만큼, 최대 [maxWait]까지 막는다.
 * 근거: plasurf-docs design/authentication.md "로그인 실패 제한"
 */
data class LoginThrottleRule(
    val threshold: Int,
    val window: Duration,
    val firstWait: Duration,
    val maxWait: Duration,
) {
    init {
        // 첫 실패는 행을 새로 넣기만 하고 차단하지 않으므로 기준은 2회 이상이어야 한다.
        require(threshold >= 2) { "차단 기준 횟수는 2 이상이어야 한다: $threshold" }
        require(!window.isNegative && !window.isZero) { "집계 구간은 0보다 커야 한다" }
        require(!firstWait.isNegative && !firstWait.isZero && firstWait <= maxWait) { "첫 대기는 0보다 크고 최대 대기 이하여야 한다" }
    }
}

/** 관리자(`ADMIN`) 로그인의 대상별 차단 기준. */
data class LoginThrottleRules(
    val account: LoginThrottleRule,
    val source: LoginThrottleRule,
) {
    fun of(scope: LoginThrottleScope): LoginThrottleRule =
        when (scope) {
            LoginThrottleScope.ACCOUNT -> account
            LoginThrottleScope.SOURCE -> source
        }

    companion object {
        /** `expires_at`: 마지막 실패 후 24시간과 차단 종료 중 늦은 시각 (계약 공통 규칙). */
        val RETENTION: Duration = Duration.ofHours(24)
    }
}

/**
 * 인스턴스당 동시에 처리하는 로그인 수와 자리를 기다리는 최대 시간.
 * 로그인은 잠금을 쥔 채 Argon2id 검증을 해 DB 연결을 붙잡으므로, 연결을 얻기 전에 수를 제한한다.
 */
data class LoginConcurrencyLimit(
    val maxConcurrent: Int,
    val maxWait: Duration,
) {
    init {
        require(maxConcurrent >= 1) { "동시 로그인 수는 1 이상이어야 한다: $maxConcurrent" }
        // 0이면 자리가 잠깐만 차도 모든 로그인이 바로 429가 된다. 계약은 "잠시 기다려도 자리가 나지 않으면" 429라고 한다.
        require(!maxWait.isNegative && !maxWait.isZero) { "동시 로그인 대기 시간은 0보다 커야 한다: $maxWait" }
    }
}

/** 집계 행의 키. 정규화 이메일과 접속 출처의 HMAC이며 원문은 들고 다니지 않는다. */
class LoginThrottleKeys(
    val account: ByteArray,
    val source: ByteArray,
) {
    fun of(scope: LoginThrottleScope): ByteArray =
        when (scope) {
            LoginThrottleScope.ACCOUNT -> account
            LoginThrottleScope.SOURCE -> source
        }

    override fun toString(): String = "LoginThrottleKeys(<hidden>)"
}

/**
 * 로그인 시도 제한 중. [retryAfter]는 `Retry-After`(초 올림)로 나간다.
 * CONTRACT-GAP(#23): 관리자 로그인 429의 코드가 계약에 없어 회원과 같은 `LOGIN_RATE_LIMITED`를 쓴다.
 */
class LoginRateLimitedException(
    retryAfter: Duration,
) : DomainException(
        kind = ErrorKind.RATE_LIMITED,
        code = "LOGIN_RATE_LIMITED",
        // 문구는 계약에 없어 plasurf-api ErrorCode.LOGIN_RATE_LIMITED와 같게 했다. 이메일 차단인지 출처 차단인지 말하지 않는다.
        clientMessage = "로그인 시도가 너무 많습니다. 잠시 후 다시 시도해 주세요.",
        retryAfter = retryAfter,
    )
