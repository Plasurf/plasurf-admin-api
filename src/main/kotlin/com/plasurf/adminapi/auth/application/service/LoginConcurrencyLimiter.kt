package com.plasurf.adminapi.auth.application.service

import com.plasurf.adminapi.auth.domain.LoginConcurrencyLimit
import com.plasurf.adminapi.auth.domain.LoginRateLimitedException
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeoutOrNull
import org.springframework.stereotype.Service
import java.time.Duration

/**
 * 한 인스턴스에서 동시에 처리하는 로그인 수를 DB 연결을 얻기 전에 제한한다.
 *
 * 로그인은 같은 이메일·출처의 잠금을 쥔 채 Argon2id 검증을 하고, 잠금을 기다리는 요청도 DB 연결을 붙잡는다. 제한이 없으면
 * 요청이 몰릴 때 연결 풀이 차서 로그인과 무관한 API까지 멈춘다. plasurf-api `LoginConcurrencyLimiter`와 같은 방식이다.
 * 자리를 기다리다 넘치면 `429`와 `Retry-After: 1`이고 실패로 세지 않는다 (plasurf-docs design/authentication.md "로그인 실패 제한").
 */
@Service
class LoginConcurrencyLimiter(
    private val limit: LoginConcurrencyLimit,
) {
    // kotlinx Semaphore는 기다린 순서대로 자리를 준다.
    private val permits = Semaphore(limit.maxConcurrent)

    suspend fun <T> withPermit(block: suspend () -> T): T {
        withTimeoutOrNull(limit.maxWait.toMillis()) { permits.acquire() } ?: throw LoginRateLimitedException(BUSY_RETRY_AFTER)
        try {
            return block()
        } finally {
            permits.release()
        }
    }

    private companion object {
        /** 차단이 아니라 순간 혼잡이라 짧게 둔다. */
        val BUSY_RETRY_AFTER: Duration = Duration.ofSeconds(1)
    }
}
