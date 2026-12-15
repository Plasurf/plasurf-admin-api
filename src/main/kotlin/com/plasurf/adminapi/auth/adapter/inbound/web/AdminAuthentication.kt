package com.plasurf.adminapi.auth.adapter.inbound.web

import com.plasurf.adminapi.auth.domain.AuthenticatedAdmin
import org.springframework.security.authentication.AbstractAuthenticationToken

/**
 * 세션 확인을 통과한 요청의 보안 컨텍스트 값. 컨트롤러는 `@AuthenticationPrincipal`로 [AuthenticatedAdmin]을 받는다.
 *
 * 역할은 Spring 권한(`GrantedAuthority`)으로 옮기지 않는다. 역할 판정은 유스케이스가 [AuthenticatedAdmin.roles]로 한다.
 */
class AdminAuthentication(
    private val admin: AuthenticatedAdmin,
) : AbstractAuthenticationToken(emptyList()) {
    init {
        isAuthenticated = true
    }

    override fun getPrincipal(): AuthenticatedAdmin = admin

    // 세션 토큰은 보안 컨텍스트에 두지 않는다.
    override fun getCredentials(): Any? = null
}
