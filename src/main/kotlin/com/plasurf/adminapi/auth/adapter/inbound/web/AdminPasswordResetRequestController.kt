package com.plasurf.adminapi.auth.adapter.inbound.web

import com.plasurf.adminapi.auth.application.port.inbound.RequestAdminPasswordResetCommand
import com.plasurf.adminapi.auth.application.port.inbound.RequestAdminPasswordResetUseCase
import com.plasurf.adminapi.shared.web.PRIVATE_NO_STORE
import jakarta.validation.Validator
import org.springframework.http.ResponseEntity
import org.springframework.http.server.reactive.ServerHttpRequest
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController

/**
 * 관리자 비밀번호 재설정 요청. 세션 없이 연다.
 * 계약: plasurf-docs design/api/admin.md "관리자 비밀번호 재설정 요청", openapi/admin/authentication.yaml `POST /auth/password-reset-requests`
 */
@RestController
class AdminPasswordResetRequestController(
    private val requestReset: RequestAdminPasswordResetUseCase,
    private val validator: Validator,
) {
    @PostMapping("/auth/password-reset-requests")
    suspend fun request(
        @RequestBody request: AdminPasswordResetEmailRequest,
        httpRequest: ServerHttpRequest,
    ): ResponseEntity<Void> {
        requestReset.request(RequestAdminPasswordResetCommand(validator.normalizedEmail(request.email), httpRequest.sourceAddress()))
        return ResponseEntity.accepted().cacheControl(PRIVATE_NO_STORE).build()
    }
}

/** OpenAPI: EmailRequest */
data class AdminPasswordResetEmailRequest(
    val email: String?,
) {
    override fun toString(): String = "AdminPasswordResetEmailRequest(email=<hidden>)"
}
