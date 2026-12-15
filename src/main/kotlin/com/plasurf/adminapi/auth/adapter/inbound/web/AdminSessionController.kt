package com.plasurf.adminapi.auth.adapter.inbound.web

import com.plasurf.adminapi.auth.application.port.inbound.SignOutAdminUseCase
import com.plasurf.adminapi.shared.auth.AuthenticatedAdmin
import org.springframework.http.CacheControl
import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

/**
 * 현재 관리자 세션 조회와 로그아웃. 두 경로 모두 세션이 필요하고, 세션 확인은 [AdminSessionAuthenticationFilter]가 먼저 한다.
 * 계약: plasurf-docs design/api/admin.md "관리자 로그아웃", "내 관리자 계정 조회"
 */
@RestController
class AdminSessionController(
    private val signOut: SignOutAdminUseCase,
) {
    // 세션 확인이 방금 계정·역할을 새로 읽었으므로 다시 조회하지 않는다.
    @GetMapping("/me")
    fun me(
        @AuthenticationPrincipal admin: AuthenticatedAdmin,
    ): ResponseEntity<AdminSessionResponse> =
        ResponseEntity
            .ok()
            .cacheControl(PRIVATE_NO_STORE)
            .body(AdminSessionResponse.from(admin))

    @DeleteMapping("/auth/session")
    suspend fun signOut(
        @AuthenticationPrincipal admin: AuthenticatedAdmin,
    ): ResponseEntity<Void> {
        signOut.signOut(admin.sessionId)
        return ResponseEntity
            .noContent()
            .cacheControl(PRIVATE_NO_STORE)
            .header(HttpHeaders.SET_COOKIE, AdminSessionCookie.expired().toString())
            .build()
    }

    private companion object {
        val PRIVATE_NO_STORE: CacheControl = CacheControl.noStore().cachePrivate()
    }
}
