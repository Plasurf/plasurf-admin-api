package com.plasurf.adminapi.auth.application.service

import com.plasurf.adminapi.auth.domain.LoginConcurrencyLimit
import com.plasurf.adminapi.auth.domain.LoginRateLimitedException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Duration

// plasurf-docs design/authentication.md "로그인 실패 제한"(혼잡하면 429와 Retry-After 1, 실패로 세지 않음)
class LoginConcurrencyLimiterTest {
    @Test
    @DisplayName("자리가 모두 찼고 기다려도 나지 않으면 Retry-After 1초의 LOGIN_RATE_LIMITED로 끝내고 작업을 실행하지 않는다")
    fun rejectsWhenNoPermitFreesUp() =
        runTest {
            val limiter = LoginConcurrencyLimiter(LoginConcurrencyLimit(maxConcurrent = 1, maxWait = Duration.ofMillis(100)))
            val holding = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val holder =
                launch {
                    limiter.withPermit {
                        holding.complete(Unit)
                        release.await()
                    }
                }
            holding.await()

            var ran = false
            val failure = runCatching { limiter.withPermit { ran = true } }.exceptionOrNull()

            assertThat(failure).isInstanceOf(LoginRateLimitedException::class.java)
            assertThat((failure as LoginRateLimitedException).retryAfter).isEqualTo(Duration.ofSeconds(1))
            assertThat(ran).isFalse()
            release.complete(Unit)
            holder.join()
        }

    @Test
    @DisplayName("작업이 실패해도 자리를 돌려줘 다음 시도가 들어갈 수 있다")
    fun releasesPermitOnFailure() =
        runTest {
            val limiter = LoginConcurrencyLimiter(LoginConcurrencyLimit(maxConcurrent = 1, maxWait = Duration.ofMillis(100)))

            runCatching { limiter.withPermit { error("의도한 실패") } }

            assertThat(limiter.withPermit { "들어감" }).isEqualTo("들어감")
        }

    @Test
    @DisplayName("동시 로그인 수가 1보다 작거나 대기 시간이 0 이하면 설정을 만들 수 없다")
    fun rejectsInvalidLimits() {
        assertThatThrownBy { LoginConcurrencyLimit(maxConcurrent = 0, maxWait = Duration.ofSeconds(2)) }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { LoginConcurrencyLimit(maxConcurrent = 2, maxWait = Duration.ZERO) }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { LoginConcurrencyLimit(maxConcurrent = 2, maxWait = Duration.ofMillis(-1)) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }
}
