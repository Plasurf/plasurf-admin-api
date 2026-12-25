package com.plasurf.adminapi.auth.adapter.inbound.web

import com.plasurf.adminapi.auth.domain.SourceAddress
import com.plasurf.adminapi.shared.error.ValidationFailedException
import com.plasurf.adminapi.shared.input.InputNormalization
import jakarta.validation.Validator
import jakarta.validation.constraints.Email
import org.springframework.http.server.reactive.ServerHttpRequest

// 세션 없이 여는 요청(로그인, 비밀번호 재설정 요청)이 함께 쓰는 입력 해석.

private const val FORWARDED_FOR = "X-Forwarded-For"

/** 로드밸런서가 덧붙인 X-Forwarded-For를 읽는다. Spring의 전달 헤더 처리는 꺼 둬(기본값) 원격 주소는 실제 연결 상대다. */
internal fun ServerHttpRequest.sourceAddress(): SourceAddress =
    SourceAddress.resolve(
        forwardedFor = headers.getOrEmpty(FORWARDED_FOR),
        remoteAddress = remoteAddress?.address?.hostAddress,
    )

/**
 * 정규화한 이메일. 없거나 형식이 틀리면 `400 VALIDATION_FAILED`다.
 * 저장할 수 없는 문자는 정리하기 전에 검사하고, 바꾸거나 지우지 않고 입력 오류로 본다 (docs/conventions.md "입력 검증").
 */
internal fun Validator.normalizedEmail(raw: String?): String {
    if (raw == null || InputNormalization.hasUnstorableCharacter(raw)) throw ValidationFailedException()
    val email = InputNormalization.email(raw)
    if (email.isEmpty() || validateValue(EmailFormat::class.java, "email", email).isNotEmpty()) throw ValidationFailedException()
    return email
}

/** 앞뒤 공백을 지운 값에 적용하는 형식 기준. plasurf-api `LoginRequest`와 같은 `@Email`이다. */
internal class EmailFormat(
    @field:Email val email: String?,
)
