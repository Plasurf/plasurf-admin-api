package com.plasurf.adminapi.config

import com.plasurf.adminapi.auth.adapter.outbound.crypto.HmacLoginThrottleKeyAdapter
import com.plasurf.adminapi.auth.domain.LoginConcurrencyLimit
import com.plasurf.adminapi.auth.domain.LoginThrottleRule
import com.plasurf.adminapi.auth.domain.LoginThrottleRules
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Duration

/**
 * 관리자 로그인 실패 제한 설정. 근거: plasurf-docs design/authentication.md "로그인 실패 제한"
 *
 * CONTRACT-GAP(#23): 관리자 기준 수치와 동시 처리 한도가 계약에서 미결정이다. 기본값(`application.yaml`)은 #23의 제안값
 * (계정 15분 5회 → 5분·두 배·최대 1시간, 출처 15분 20회 → 15분·두 배·최대 2시간)이고, 환경 변수로 바꿀 수 있게 설정값으로 둔다.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(LoginThrottleProperties::class)
class LoginThrottleConfig {
    @Bean
    fun loginThrottleRules(properties: LoginThrottleProperties) =
        LoginThrottleRules(account = properties.account.toRule(), source = properties.source.toRule())

    @Bean
    fun loginConcurrencyLimit(properties: LoginThrottleProperties) =
        LoginConcurrencyLimit(maxConcurrent = properties.concurrency.maxConcurrent, maxWait = properties.concurrency.maxWait)

    @Bean
    fun loginThrottleKeyAdapter(properties: LoginThrottleProperties) = HmacLoginThrottleKeyAdapter(properties.hmacKey)
}

/**
 * `plasurf.login-throttle.*`
 *
 * @property hmacKey 집계 키의 HMAC 키. 다른 용도와 나눈 전용 키, 32바이트 이상. 환경 변수 `ADMIN_LOGIN_THROTTLE_HMAC_KEY`로만 받고
 *   기본값이 없어 빠지면 시작할 때 실패한다.
 */
@ConfigurationProperties("plasurf.login-throttle")
data class LoginThrottleProperties(
    val hmacKey: String,
    val account: Rule,
    val source: Rule,
    val concurrency: Concurrency,
) {
    data class Rule(
        val threshold: Int,
        val window: Duration,
        val firstWait: Duration,
        val maxWait: Duration,
    ) {
        fun toRule() = LoginThrottleRule(threshold, window, firstWait, maxWait)
    }

    data class Concurrency(
        val maxConcurrent: Int,
        val maxWait: Duration,
    )

    // 비밀값이 들어 있어 기본 toString을 쓰지 않는다.
    override fun toString(): String = "LoginThrottleProperties(account=$account, source=$source, concurrency=$concurrency)"
}
