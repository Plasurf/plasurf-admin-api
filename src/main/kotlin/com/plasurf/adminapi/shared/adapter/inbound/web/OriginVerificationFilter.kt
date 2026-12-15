package com.plasurf.adminapi.shared.adapter.inbound.web

import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.web.server.authorization.ServerAccessDeniedHandler
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatcher
import org.springframework.web.server.ServerWebExchange
import org.springframework.web.server.WebFilter
import org.springframework.web.server.WebFilterChain
import reactor.core.publisher.Mono

/**
 * 상태를 바꾸는 요청의 `Origin`을 허용 출처와 정확히 비교한다. 없거나 다르면 `403`이다.
 *
 * 로그인과 쿠키로 인증하는 변경 요청이 대상이다. 세션 없이 일회용 링크로만 처리하는 경로는 [exempt]로 뺀다.
 * Spring Security의 CSRF 토큰 대신 이 검사를 쓴다. 관리자 웹과 API가 같은 출처라 계약이 Origin 비교로 정했다.
 * 근거: plasurf-docs infrastructure/deployment.md "쿠키와 요청 출처 검증", "관리자 접근"
 *
 * 세션 확인보다 먼저 돌아서, 출처가 틀린 요청은 세션 유무와 관계없이 `403`이고 저장소를 조회하지 않는다.
 * WebFlux가 `WebFilter` 빈을 보안 체인 밖에도 등록하므로 빈으로 만들지 않고 `SecurityConfig`가 체인에만 넣는다.
 *
 * @param allowedOrigin 브라우저가 보내는 직렬화 형식(`scheme://host[:port]`, 기본 포트 생략, 소문자)의 허용 출처
 */
class OriginVerificationFilter(
    private val allowedOrigin: String,
    private val exempt: ServerWebExchangeMatcher,
    private val accessDeniedHandler: ServerAccessDeniedHandler,
) : WebFilter {
    override fun filter(
        exchange: ServerWebExchange,
        chain: WebFilterChain,
    ): Mono<Void> {
        if (exchange.request.method in SAFE_METHODS) return chain.filter(exchange)
        return exempt.matches(exchange).flatMap { match ->
            if (match.isMatch || hasAllowedOrigin(exchange)) {
                chain.filter(exchange)
            } else {
                accessDeniedHandler.handle(exchange, AccessDeniedException("허용하지 않은 요청 출처"))
            }
        }
    }

    // 헤더가 여러 개면 어느 값을 믿을지 정할 수 없어 거절한다. 대소문자나 끝의 `/`도 다르면 거절한다.
    private fun hasAllowedOrigin(exchange: ServerWebExchange): Boolean =
        exchange.request.headers.getOrEmpty(HttpHeaders.ORIGIN) == listOf(allowedOrigin)

    private companion object {
        val SAFE_METHODS = setOf(HttpMethod.GET, HttpMethod.HEAD, HttpMethod.OPTIONS, HttpMethod.TRACE)
    }
}
