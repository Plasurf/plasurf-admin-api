package com.plasurf.adminapi.config

import com.plasurf.adminapi.shared.adapter.inbound.web.ForbiddenAccessDeniedHandler
import com.plasurf.adminapi.shared.adapter.inbound.web.SessionUnavailableEntryPoint
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.security.config.web.server.ServerHttpSecurity
import org.springframework.security.web.server.SecurityWebFilterChain

@Configuration(proxyBeanMethods = false)
class SecurityConfig {
    @Bean
    fun securityWebFilterChain(
        http: ServerHttpSecurity,
        entryPoint: SessionUnavailableEntryPoint,
        accessDeniedHandler: ForbiddenAccessDeniedHandler,
    ): SecurityWebFilterChain =
        http
            // 보안 필터의 실패도 다른 API 오류와 같은 본문으로 응답한다 (docs/conventions.md "오류 응답").
            .exceptionHandling { handling ->
                handling.authenticationEntryPoint(entryPoint).accessDeniedHandler(accessDeniedHandler)
            }.csrf { csrf -> csrf.accessDeniedHandler(accessDeniedHandler) }
            // DB에 저장하는 관리자 세션을 구현하기 전까지는 어떤 API도 열지 않는다.
            .authorizeExchange { exchanges ->
                exchanges
                    .pathMatchers("/actuator/health", "/actuator/health/liveness", "/actuator/health/readiness")
                    .permitAll()
                    .anyExchange()
                    .denyAll()
            }.httpBasic { it.disable() }
            .formLogin { it.disable() }
            .logout { it.disable() }
            .build()
}
