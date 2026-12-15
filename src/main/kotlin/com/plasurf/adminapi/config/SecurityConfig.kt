package com.plasurf.adminapi.config

import com.plasurf.adminapi.auth.adapter.inbound.web.AdminSessionAuthenticationFilter
import com.plasurf.adminapi.auth.application.port.inbound.AuthenticateAdminUseCase
import com.plasurf.adminapi.shared.adapter.inbound.web.ApiPaths
import com.plasurf.adminapi.shared.adapter.inbound.web.ForbiddenAccessDeniedHandler
import com.plasurf.adminapi.shared.adapter.inbound.web.OriginVerificationFilter
import com.plasurf.adminapi.shared.adapter.inbound.web.SessionUnavailableEntryPoint
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpMethod
import org.springframework.security.config.web.server.SecurityWebFiltersOrder
import org.springframework.security.config.web.server.ServerHttpSecurity
import org.springframework.security.web.server.SecurityWebFilterChain
import org.springframework.security.web.server.context.NoOpServerSecurityContextRepository
import org.springframework.security.web.server.util.matcher.OrServerWebExchangeMatcher
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatcher
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatchers.pathMatchers

/**
 * 요청 보안 규칙. 순서: 요청 출처 확인 → 세션 확인 → 인가.
 *
 * - 상태 확인, 로그인, 일회용 링크 경로는 세션 없이 연다. 나머지는 모두 관리자 세션이 필요하다.
 * - 역할 판정은 여기서 하지 않고 각 유스케이스가 한다.
 * - Spring Security의 CSRF 토큰 대신 [OriginVerificationFilter]를 쓴다.
 * 근거: plasurf-docs infrastructure/deployment.md "관리자 접근", "쿠키와 요청 출처 검증", design/api/admin.md "관리자 인증"
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AdminSecurityProperties::class)
class SecurityConfig {
    @Bean
    fun securityWebFilterChain(
        http: ServerHttpSecurity,
        properties: AdminSecurityProperties,
        authenticateAdmin: AuthenticateAdminUseCase,
        entryPoint: SessionUnavailableEntryPoint,
        accessDeniedHandler: ForbiddenAccessDeniedHandler,
    ): SecurityWebFilterChain {
        val originCheck = OriginVerificationFilter(properties.allowedOrigin, ONE_TIME_LINK_ENDPOINTS, accessDeniedHandler)
        val sessionCheck = AdminSessionAuthenticationFilter(authenticateAdmin, SESSIONLESS_ENDPOINTS)
        return http
            // 보안 필터의 실패도 다른 API 오류와 같은 본문으로 응답한다 (docs/conventions.md "오류 응답").
            .exceptionHandling { handling ->
                handling.authenticationEntryPoint(entryPoint).accessDeniedHandler(accessDeniedHandler)
            }.csrf { it.disable() }
            .addFilterAt(originCheck, SecurityWebFiltersOrder.CSRF)
            .addFilterAt(sessionCheck, SecurityWebFiltersOrder.AUTHENTICATION)
            .authorizeExchange { exchanges ->
                exchanges
                    .matchers(SESSIONLESS_ENDPOINTS)
                    .permitAll()
                    .anyExchange()
                    .authenticated()
            }.httpBasic { it.disable() }
            .formLogin { it.disable() }
            .logout { it.disable() }
            // 세션은 쿠키 토큰으로 요청마다 저장소에서 확인한다. Spring의 WebSession에 보안 컨텍스트를 두지 않는다.
            .securityContextRepository(NoOpServerSecurityContextRepository.getInstance())
            .requestCache { it.disable() }
            .build()
    }

    private companion object {
        /** 세션 없이 일회용 이메일 링크나 이메일만으로 처리하는 경로. 쿠키로 인증하지 않아 `Origin` 검사 대상이 아니다. */
        val ONE_TIME_LINK_ENDPOINTS: ServerWebExchangeMatcher =
            pathMatchers(
                HttpMethod.POST,
                "${ApiPaths.BASE}/auth/link-validations",
                "${ApiPaths.BASE}/auth/invitation-acceptances",
                "${ApiPaths.BASE}/auth/password-reset-requests",
                "${ApiPaths.BASE}/auth/password-resets",
            )

        /** 관리자 세션 없이 여는 경로. 로그인은 세션이 없지만 `Origin` 검사 대상이다. */
        val SESSIONLESS_ENDPOINTS: ServerWebExchangeMatcher =
            OrServerWebExchangeMatcher(
                pathMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/liveness", "/actuator/health/readiness"),
                pathMatchers(HttpMethod.POST, "${ApiPaths.BASE}/auth/session"),
                ONE_TIME_LINK_ENDPOINTS,
            )
    }
}
