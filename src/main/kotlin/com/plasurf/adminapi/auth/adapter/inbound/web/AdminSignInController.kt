package com.plasurf.adminapi.auth.adapter.inbound.web

import com.plasurf.adminapi.auth.application.port.inbound.SignInAdminCommand
import com.plasurf.adminapi.auth.application.port.inbound.SignInAdminUseCase
import com.plasurf.adminapi.auth.domain.SourceAddress
import com.plasurf.adminapi.shared.adapter.inbound.web.CommonError
import com.plasurf.adminapi.shared.domain.DomainException
import com.plasurf.adminapi.shared.domain.ErrorKind
import com.plasurf.adminapi.shared.domain.InputNormalization
import jakarta.validation.Validator
import org.springframework.http.CacheControl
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
        val result = signIn.signIn(toCommand(request, sourceOf(httpRequest)))
        return ResponseEntity
            .ok()
            .cacheControl(CacheControl.noStore().cachePrivate())
            .header(HttpHeaders.SET_COOKIE, AdminSessionCookie.issued(result.sessionToken).toString())
            .body(AdminSessionResponse.from(result.admin))
    }

    // 형식 오류는 어느 필드인지 알리지 않는다. 프레임워크 단계 입력 오류와 같게 fieldErrors 없이 보낸다 (docs/conventions.md "오류 응답").
    private fun toCommand(
        request: SignInAdminRequest,
        source: SourceAddress,
    ): SignInAdminCommand {
        val rawEmail = request.email
        val password = request.password
        if (rawEmail == null || password == null) throw invalid()
        // 정리하기 전에 검사한다. 저장할 수 없는 문자는 바꾸거나 지우지 않고 입력 오류다 (docs/conventions.md "입력 검증").
        if (InputNormalization.hasUnstorableCharacter(rawEmail) || InputNormalization.hasUnstorableCharacter(password)) throw invalid()
        val email = InputNormalization.email(rawEmail)
        if (email.isEmpty() || validator.validateValue(SignInAdminRequest::class.java, "email", email).isNotEmpty()) throw invalid()
        return SignInAdminCommand(email = email, password = password, source = source)
    }

    // 로드밸런서가 덧붙인 X-Forwarded-For를 읽는다. Spring의 전달 헤더 처리는 꺼 둬(기본값) 원격 주소는 실제 연결 상대다.
    private fun sourceOf(request: ServerHttpRequest): SourceAddress =
        SourceAddress.resolve(
            forwardedFor = request.headers.getOrEmpty(FORWARDED_FOR),
            remoteAddress = request.remoteAddress?.address?.hostAddress,
        )

    private companion object {
        const val FORWARDED_FOR = "X-Forwarded-For"
    }

    private fun invalid() = CommonError.VALIDATION_FAILED.let { DomainException(ErrorKind.INVALID, it.code, it.message) }
}
