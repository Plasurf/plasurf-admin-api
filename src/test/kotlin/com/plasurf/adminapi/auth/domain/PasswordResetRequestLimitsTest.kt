package com.plasurf.adminapi.auth.domain

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant

// plasurf-docs design/authentication.md "비밀번호 재설정 요청 한도"
class PasswordResetRequestLimitsTest {
    private val now = Instant.parse("2026-12-25T03:00:00Z")

    private fun minutesAgo(vararg minutes: Long) = minutes.map { now.minus(Duration.ofMinutes(it)) }

    @Test
    @DisplayName("출처는 60분에 10번, 이메일은 3번까지 허용한다")
    fun allowsUpToLimit() {
        val nine = LongArray(9) { it + 1L }

        assertThat(PasswordResetRequestLimits.retryAfter(PasswordResetRequestScope.SOURCE, minutesAgo(*nine), now)).isNull()
        assertThat(PasswordResetRequestLimits.retryAfter(PasswordResetRequestScope.SOURCE, minutesAgo(*nine, 10), now)).isNotNull()
        assertThat(PasswordResetRequestLimits.retryAfter(PasswordResetRequestScope.EMAIL, minutesAgo(1, 2), now)).isNull()
        assertThat(PasswordResetRequestLimits.retryAfter(PasswordResetRequestScope.EMAIL, minutesAgo(1, 2, 3), now)).isNotNull()
    }

    @Test
    @DisplayName("다시 시도할 수 있는 때는 순서와 관계없이 가장 오래된 요청이 60분 구간에서 빠지는 시각이다")
    fun retryAfterFollowsOldestRequest() {
        val retryAfter = PasswordResetRequestLimits.retryAfter(PasswordResetRequestScope.EMAIL, minutesAgo(5, 50, 20), now)

        assertThat(retryAfter).isEqualTo(Duration.ofMinutes(10))
    }
}
