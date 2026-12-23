package com.plasurf.adminapi.config

import com.plasurf.adminapi.auth.domain.LoginThrottleRule
import com.plasurf.adminapi.auth.domain.LoginThrottleRules
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import java.time.Duration

// application.yaml의 기본값이 계약의 ADMIN 기준과 같은지 본다. 근거: plasurf-docs design/authentication.md "로그인 실패 제한"
class LoginThrottleConfigTest {
    @Test
    @DisplayName("기본 차단 기준은 계정 15분 5회·5분~30분, 출처 15분 20회·15분~1시간이다")
    fun defaultsFollowContract() {
        ApplicationContextRunner()
            .withInitializer(ConfigDataApplicationContextInitializer())
            .withUserConfiguration(LoginThrottleConfig::class.java)
            .run { context ->
                val window = Duration.ofMinutes(15)
                assertThat(context.getBean(LoginThrottleRules::class.java)).isEqualTo(
                    LoginThrottleRules(
                        account = LoginThrottleRule(5, window, firstWait = Duration.ofMinutes(5), maxWait = Duration.ofMinutes(30)),
                        source = LoginThrottleRule(20, window, firstWait = Duration.ofMinutes(15), maxWait = Duration.ofHours(1)),
                    ),
                )
            }
    }
}
