package com.plasurf.adminapi.auth.adapter.inbound.web

/**
 * OpenAPI: AdminLoginRequest
 *
 * 필드를 nullable로 받아 누락도 컨트롤러에서 `400 VALIDATION_FAILED`로 처리한다. 이메일 형식은 [normalizedEmail]이 본다.
 */
data class SignInAdminRequest(
    val email: String?,
    val password: String?,
) {
    // 기본 toString은 이메일과 비밀번호를 찍는다 (REVIEW.md R-08).
    override fun toString(): String = "SignInAdminRequest(email=<hidden>, password=<hidden>)"
}
