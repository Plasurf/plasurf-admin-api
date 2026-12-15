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

    /**
     * 요청의 세션 토큰. 같은 이름의 쿠키가 여러 개면 세션이 없는 것으로 본다.
     *
     * 발급 쿠키는 `Domain`이 없어 이 호스트에 하나뿐이다. 둘 이상이면 다른 하위 도메인이 `Domain`이나 더 긴 `Path`로 심은
     * 쿠키가 섞인 것이고, 브라우저가 보내는 순서로는 어느 쪽이 이 서버가 발급한 것인지 알 수 없다. 첫 값을 고르면 남이 심은
     * 세션으로 요청이 처리될 수 있어 거절한다.
     */
    fun tokenOf(request: ServerHttpRequest): String? =
        request.cookies[NAME]
            ?.singleOrNull()
            ?.value
            ?.takeIf { it.isNotEmpty() }

    /**
     * 로그인 응답의 `Set-Cookie`. `Max-Age`를 두지 않아 브라우저를 닫으면 사라진다. 만료는 서버가 세션 행으로 판정하므로
     * 쿠키 수명에 기대지 않는다.
     */
    fun issued(token: String): ResponseCookie = base(token).build()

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
