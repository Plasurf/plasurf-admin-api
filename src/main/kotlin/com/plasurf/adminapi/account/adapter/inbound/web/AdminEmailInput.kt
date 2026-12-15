package com.plasurf.adminapi.account.adapter.inbound.web

import com.plasurf.adminapi.shared.error.DomainException
import com.plasurf.adminapi.shared.error.ErrorKind
import com.plasurf.adminapi.shared.input.InputNormalization
import jakarta.validation.Validator
import jakarta.validation.constraints.Email
import org.springframework.stereotype.Component

/**
 * 관리자 이메일 입력(목록의 `email` 쿼리, 초대 본문의 `email`)을 정리하고 형식을 본다. OpenAPI `format: email`.
 *
 * 저장할 수 없는 문자는 바꾸지 않고 입력 오류이고(docs/conventions.md "입력 검증"), 앞뒤 공백 제거·소문자로 정리한 값이
 * 이메일 형식이 아니면 `400 VALIDATION_FAILED`다. 형식 기준은 plasurf-api `LoginRequest`와 같은 `@Email`이다.
 */
@Component
class AdminEmailInput(
    private val validator: Validator,
) {
    fun normalize(raw: String): String {
        if (InputNormalization.hasUnstorableCharacter(raw)) throw invalid()
        val email = InputNormalization.email(raw)
        if (email.isEmpty() || validator.validateValue(EmailHolder::class.java, "email", email).isNotEmpty()) throw invalid()
        return email
    }

    private fun invalid() = DomainException(ErrorKind.INVALID, "VALIDATION_FAILED", "입력값을 확인해 주세요.")

    /** `@Email` 검사를 값 하나에 쓰려고 둔 그릇이다. */
    private class EmailHolder(
        @field:Email
        val email: String?,
    )
}
