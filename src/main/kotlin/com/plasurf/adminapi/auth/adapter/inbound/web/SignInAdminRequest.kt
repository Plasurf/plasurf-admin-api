package com.plasurf.adminapi.auth.adapter.inbound.web

import jakarta.validation.constraints.Email

/**
 * OpenAPI: AdminLoginRequest
 *
 * 필드를 nullable로 받아 누락도 컨트롤러에서 `400 VALIDATION_FAILED`로 처리한다. `@Email`은 앞뒤 공백을 지운 값에
 * [AdminSignInController]가 적용한다(plasurf-api `LoginRequest`와 같은 형식 기준).
 */
data class SignInAdminRequest(
    @field:Email
    val email: String?,
    val password: String?,
) {
    // 기본 toString은 이메일과 비밀번호를 찍는다 (REVIEW.md R-08).
    override fun toString(): String = "SignInAdminRequest(email=<hidden>, password=<hidden>)"
}
