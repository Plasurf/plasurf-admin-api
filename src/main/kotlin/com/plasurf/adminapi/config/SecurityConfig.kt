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
            // Security failures use the same error body as the rest of the API (docs/conventions.md "오류 응답").
            .exceptionHandling { handling ->
                handling.authenticationEntryPoint(entryPoint).accessDeniedHandler(accessDeniedHandler)
            }.csrf { csrf -> csrf.accessDeniedHandler(accessDeniedHandler) }
            // No API endpoint is exposed until the database-backed administrator session is implemented.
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
