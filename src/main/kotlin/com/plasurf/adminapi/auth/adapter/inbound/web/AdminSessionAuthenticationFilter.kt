package com.plasurf.adminapi.auth.adapter.inbound.web

import com.plasurf.adminapi.auth.application.port.inbound.AuthenticateAdminUseCase
import com.plasurf.adminapi.shared.web.requestLogContext
import kotlinx.coroutines.reactor.mono
import org.springframework.security.core.context.ReactiveSecurityContextHolder
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatcher
import org.springframework.web.server.ServerWebExchange
import org.springframework.web.server.WebFilter
import org.springframework.web.server.WebFilterChain
import reactor.core.publisher.Mono
import java.util.Optional

/**
 * 세션 쿠키로 관리자를 확인해 보안 컨텍스트에 넣는다. 세션이 필요한 요청에서만 저장소를 조회한다.
 *
 * 확인에 실패해도 여기서 응답하지 않고 익명으로 넘긴다. 세션이 필요한 경로면 인가 단계가 `401 SESSION_UNAVAILABLE`로 막고,
 * 로그인처럼 세션 없이 여는 경로는 오래된 쿠키가 남아 있어도 그대로 처리된다.
 * Spring `AuthenticationWebFilter`는 실패를 곧바로 응답해 이 동작이 되지 않아 쓰지 않았다.
 *
 * WebFlux가 `WebFilter` 빈을 보안 체인 밖에도 등록하므로 빈으로 만들지 않고 `SecurityConfig`가 체인에만 넣는다.
 */
class AdminSessionAuthenticationFilter(
    private val authenticate: AuthenticateAdminUseCase,
    private val sessionNotRequired: ServerWebExchangeMatcher,
) : WebFilter {
    override fun filter(
        exchange: ServerWebExchange,
        chain: WebFilterChain,
    ): Mono<Void> {
        val token = AdminSessionCookie.tokenOf(exchange.request) ?: return chain.filter(exchange)
        return sessionNotRequired
            .matches(exchange)
            .flatMap { match ->
                if (match.isMatch) {
                    chain.filter(exchange)
                } else {
                    // mono {}는 null이면 빈 Mono가 된다. 빈 Mono에 switchIfEmpty로 체인을 이으면 체인이 두 번 돌 수 있어 Optional로 감싼다.
                    mono(exchange.requestLogContext()) { Optional.ofNullable(authenticate.authenticate(token)) }
                        .flatMap { admin ->
                            if (admin.isPresent) {
                                chain
                                    .filter(exchange)
                                    .contextWrite(ReactiveSecurityContextHolder.withAuthentication(AdminAuthentication(admin.get())))
                            } else {
                                chain.filter(exchange)
                            }
                        }
                }
            }
    }
}
