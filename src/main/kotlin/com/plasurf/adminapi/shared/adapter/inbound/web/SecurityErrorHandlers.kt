package com.plasurf.adminapi.shared.adapter.inbound.web

import org.springframework.security.access.AccessDeniedException
import org.springframework.security.core.AuthenticationException
import org.springframework.security.web.server.ServerAuthenticationEntryPoint
import org.springframework.security.web.server.authorization.ServerAccessDeniedHandler
import org.springframework.stereotype.Component
import org.springframework.web.server.ServerWebExchange
import reactor.core.publisher.Mono

/**
 * Security filter response for requests without a valid administrator session: `401 SESSION_UNAVAILABLE`.
 * Contract: plasurf-docs design/api/admin.md "관리자 세션 응답 형식".
 */
@Component
class SessionUnavailableEntryPoint(
    private val writer: ErrorResponseWriter,
) : ServerAuthenticationEntryPoint {
    override fun commence(
        exchange: ServerWebExchange,
        ex: AuthenticationException,
    ): Mono<Void> = CommonError.SESSION_UNAVAILABLE.let { writer.write(exchange, it.status, it.code, it.message) }
}

/** Security filter response when the session lacks the role, or the origin or CSRF check fails: `403 FORBIDDEN`. */
@Component
class ForbiddenAccessDeniedHandler(
    private val writer: ErrorResponseWriter,
) : ServerAccessDeniedHandler {
    override fun handle(
        exchange: ServerWebExchange,
        denied: AccessDeniedException,
    ): Mono<Void> = CommonError.FORBIDDEN.let { writer.write(exchange, it.status, it.code, it.message) }
}
