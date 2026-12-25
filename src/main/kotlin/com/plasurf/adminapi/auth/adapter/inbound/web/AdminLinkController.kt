package com.plasurf.adminapi.auth.adapter.inbound.web

import com.fasterxml.jackson.annotation.JsonInclude
import com.plasurf.adminapi.auth.application.port.inbound.AcceptAdminInvitationCommand
import com.plasurf.adminapi.auth.application.port.inbound.AcceptAdminInvitationUseCase
import com.plasurf.adminapi.auth.application.port.inbound.AdminLinkPurpose
import com.plasurf.adminapi.auth.application.port.inbound.ResetAdminPasswordCommand
import com.plasurf.adminapi.auth.application.port.inbound.ResetAdminPasswordUseCase
import com.plasurf.adminapi.auth.application.port.inbound.ValidateAdminLinkQuery
import com.plasurf.adminapi.auth.application.port.inbound.ValidateAdminLinkUseCase
import com.plasurf.adminapi.shared.error.ValidationFailedException
import com.plasurf.adminapi.shared.input.InputNormalization
import com.plasurf.adminapi.shared.web.PRIVATE_NO_STORE
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import java.time.Instant

/**
 * 초대·비밀번호 재설정 링크 사전 확인, 초대 수락, 비밀번호 재설정. 세션 없이 일회용 링크로만 처리한다(보안 설정의 `ONE_TIME_LINK_ENDPOINTS`).
 * 근거: plasurf-docs design/api/admin.md "초대·비밀번호 재설정 링크 사전 확인", "초대 수락과 비밀번호 설정", "관리자 비밀번호 재설정",
 * openapi/admin/authentication.yaml `AdminLinkValidation`, `AdminLinkStatus`, `AdminSetPasswordRequest`
 *
 * 응답은 `Cache-Control: private, no-store`다. 토큰·이메일·비밀번호는 로그에 남기지 않는다.
 */
@RestController
class AdminLinkController(
    private val validateLink: ValidateAdminLinkUseCase,
    private val acceptInvitation: AcceptAdminInvitationUseCase,
    private val resetPassword: ResetAdminPasswordUseCase,
) {
    @PostMapping("/auth/link-validations")
    suspend fun validate(
        @RequestBody request: AdminLinkValidationRequest,
    ): ResponseEntity<AdminLinkStatusResponse> {
        val purpose = PURPOSES[request.purpose] ?: throw ValidationFailedException()
        val token = request.token ?: throw ValidationFailedException()
        val result = validateLink.validate(ValidateAdminLinkQuery(purpose, token))
        return ResponseEntity.ok().cacheControl(PRIVATE_NO_STORE).body(AdminLinkStatusResponse(result.expiresAt, result.email))
    }

    @PostMapping("/auth/invitation-acceptances")
    suspend fun accept(
        @RequestBody request: AdminSetPasswordRequest,
    ): ResponseEntity<Void> {
        val (token, password) = tokenAndPassword(request)
        acceptInvitation.accept(AcceptAdminInvitationCommand(token, password))
        return ResponseEntity.noContent().cacheControl(PRIVATE_NO_STORE).build()
    }

    @PostMapping("/auth/password-resets")
    suspend fun reset(
        @RequestBody request: AdminSetPasswordRequest,
    ): ResponseEntity<Void> {
        val (token, password) = tokenAndPassword(request)
        resetPassword.reset(ResetAdminPasswordCommand(token, password))
        return ResponseEntity.noContent().cacheControl(PRIVATE_NO_STORE).build()
    }

    private fun tokenAndPassword(request: AdminSetPasswordRequest): Pair<String, String> {
        val token = request.token ?: throw ValidationFailedException()
        val password = request.password ?: throw ValidationFailedException()
        // 저장할 수 없는 문자는 바꾸거나 지우지 않고 입력 오류다 (docs/conventions.md "입력 검증").
        if (InputNormalization.hasUnstorableCharacter(password)) throw ValidationFailedException()
        return token to password
    }

    private companion object {
        /** OpenAPI `AdminLinkValidation.purpose` enum */
        val PURPOSES = mapOf("invitation" to AdminLinkPurpose.INVITATION, "passwordReset" to AdminLinkPurpose.PASSWORD_RESET)
    }
}

/** OpenAPI: AdminLinkValidation */
data class AdminLinkValidationRequest(
    val purpose: String?,
    val token: String?,
) {
    override fun toString(): String = "AdminLinkValidationRequest(purpose=$purpose, token=<hidden>)"
}

/** OpenAPI: AdminSetPasswordRequest */
data class AdminSetPasswordRequest(
    val token: String?,
    val password: String?,
) {
    override fun toString(): String = "AdminSetPasswordRequest(token=<hidden>, password=<hidden>)"
}

/** OpenAPI: AdminLinkStatus. `email`은 초대 링크에서만 있고 없으면 필드를 생략한다(OpenAPI에서 선택 필드). */
data class AdminLinkStatusResponse(
    val expiresAt: Instant,
    @field:JsonInclude(JsonInclude.Include.NON_NULL)
    val email: String?,
) {
    override fun toString(): String = "AdminLinkStatusResponse(expiresAt=$expiresAt)"
}
