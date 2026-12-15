package com.plasurf.adminapi.auth.adapter.inbound.web

import com.plasurf.adminapi.shared.adapter.inbound.web.ApiPaths
import org.springframework.http.ResponseCookie
import org.springframework.http.server.reactive.ServerHttpRequest

/**
 * 관리자 세션 쿠키 `plasurf_admin_session`.
 *
 * `Secure`, `HttpOnly`, `SameSite=Lax`, `Path=/api/v1`이고 `Domain`을 생략해 발급 호스트에만 보낸다. 지울 때도 같은 경로를 쓴다.
 * 근거: plasurf-docs infrastructure/deployment.md "쿠키와 요청 출처 검증"
 */
object AdminSessionCookie {
    const val NAME = "plasurf_admin_session"

    /** 요청의 세션 토큰. 같은 이름이 여러 개면 첫 값만 본다. */
    fun tokenOf(request: ServerHttpRequest): String? =
        request.cookies
            .getFirst(NAME)
            ?.value
            ?.takeIf { it.isNotEmpty() }

    /** 브라우저에 남은 세션 쿠키를 지우는 `Set-Cookie`. */
    fun expired(): ResponseCookie = base("").maxAge(0).build()

    private fun base(value: String): ResponseCookie.ResponseCookieBuilder =
        ResponseCookie
            .from(NAME, value)
            .secure(true)
            .httpOnly(true)
            .sameSite("Lax")
            .path(ApiPaths.BASE)
}
