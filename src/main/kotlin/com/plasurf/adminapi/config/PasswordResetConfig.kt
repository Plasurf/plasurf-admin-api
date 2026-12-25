package com.plasurf.adminapi.config

import com.plasurf.adminapi.auth.adapter.outbound.crypto.HmacPasswordResetRequestKeyAdapter
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * 비밀번호 재설정 요청 집계 키 설정. 근거: plasurf-docs design/data-model.md `password_reset_requests`
 *
 * 로그인 실패 집계와 나눈 전용 키다. 환경 변수 `ADMIN_PASSWORD_RESET_HMAC_KEY`로만 받고 기본값이 없어 빠지면 시작할 때 실패한다.
 */
@Configuration(proxyBeanMethods = false)
class PasswordResetConfig {
    @Bean
    fun passwordResetRequestKeyAdapter(
        @Value("\${plasurf.password-reset.hmac-key}") hmacKey: String,
    ) = HmacPasswordResetRequestKeyAdapter(hmacKey)
}
