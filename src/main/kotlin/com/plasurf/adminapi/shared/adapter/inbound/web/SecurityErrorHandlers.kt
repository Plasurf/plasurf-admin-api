package com.plasurf.adminapi.shared.adapter.inbound.web

import org.springframework.security.access.AccessDeniedException
import org.springframework.security.core.AuthenticationException
import org.springframework.security.web.server.ServerAuthenticationEntryPoint
import org.springframework.security.web.server.authorization.ServerAccessDeniedHandler
import org.springframework.stereotype.Component
import org.springframework.web.server.ServerWebExchange
import reactor.core.publisher.Mono

/**
 * 유효한 관리자 세션이 없는 요청에 보안 필터가 보내는 응답: `401 SESSION_UNAVAILABLE`.
 * 계약: plasurf-docs design/api/admin.md "관리자 세션 응답 형식"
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

/** 세션에 역할이 없거나 출처·CSRF 확인에 실패했을 때 보안 필터가 보내는 응답: `403 FORBIDDEN`. 거절 이유는 본문에 쓰지 않는다. */
@Component
class ForbiddenAccessDeniedHandler(
    private val writer: ErrorResponseWriter,
) : ServerAccessDeniedHandler {
    override fun handle(
        exchange: ServerWebExchange,
        denied: AccessDeniedException,
    ): Mono<Void> = CommonError.FORBIDDEN.let { writer.write(exchange, it.status, it.code, it.message) }
}
