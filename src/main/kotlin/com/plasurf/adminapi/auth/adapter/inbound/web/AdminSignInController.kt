package com.plasurf.adminapi.auth.adapter.inbound.web

import com.plasurf.adminapi.auth.application.port.inbound.SignInAdminCommand
import com.plasurf.adminapi.auth.application.port.inbound.SignInAdminUseCase
import com.plasurf.adminapi.auth.domain.SourceAddress
import com.plasurf.adminapi.shared.error.ValidationFailedException
import com.plasurf.adminapi.shared.input.InputNormalization
import com.plasurf.adminapi.shared.web.PRIVATE_NO_STORE
import jakarta.validation.Validator
import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseEntity
import org.springframework.http.server.reactive.ServerHttpRequest
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController

/**
 * 관리자 로그인. 세션 없이 열지만 `Origin` 검사는 보안 필터가 먼저 한다.
 * 계약: plasurf-docs design/api/admin.md "관리자 로그인", openapi/admin/authentication.yaml `POST /auth/session`
 */
@RestController
class AdminSignInController(
    private val signIn: SignInAdminUseCase,
    private val validator: Validator,
) {
    @PostMapping("/auth/session")
    suspend fun signIn(
        @RequestBody request: SignInAdminRequest,
        httpRequest: ServerHttpRequest,
    ): ResponseEntity<AdminSessionResponse> {
        val result = signIn.signIn(toCommand(request, httpRequest.sourceAddress()))
        return ResponseEntity
            .ok()
            .cacheControl(PRIVATE_NO_STORE)
            .header(HttpHeaders.SET_COOKIE, AdminSessionCookie.issued(result.sessionToken).toString())
            .body(AdminSessionResponse.from(result.admin))
    }

    // 형식 오류는 어느 필드인지 알리지 않는다. 프레임워크 단계 입력 오류와 같게 fieldErrors 없이 보낸다 (docs/conventions.md "오류 응답").
    private fun toCommand(
        request: SignInAdminRequest,
        source: SourceAddress,
    ): SignInAdminCommand {
        val password = request.password
        if (password == null || InputNormalization.hasUnstorableCharacter(password)) throw ValidationFailedException()
        return SignInAdminCommand(email = validator.normalizedEmail(request.email), password = password, source = source)
    }
}
