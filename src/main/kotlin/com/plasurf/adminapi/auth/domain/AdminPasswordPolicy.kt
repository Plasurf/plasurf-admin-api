package com.plasurf.adminapi.auth.domain

import com.plasurf.adminapi.shared.input.InputNormalization
import java.util.Locale

/** 새 비밀번호가 정책을 어긴 이유. `PASSWORD_INVALID`의 `password` 필드 코드다. */
enum class PasswordRejection {
    TOO_SHORT,
    TOO_LONG,
    BLOCKED,
}

/**
 * 관리자가 새로 정하는 비밀번호(초대 수락, 재설정)의 길이와 차단 목록 규칙.
 * 근거: plasurf-docs design/api/README.md "비밀번호와 사용자명 오류"(관리자 최소 15자, 최대 128자),
 * design/authentication.md "비밀번호 설정과 재설정"(앞뒤 공백 보존, NFC 뒤 코드 포인트 수, 차단 목록은 대소문자 무시)
 *
 * 회원 API(plasurf-api)의 `PasswordPolicy`와 같은 규칙이고 최소 길이만 다르다. 비밀번호는 예외 메시지와 로그에 넣지 않는다.
 *
 * @param blocked 흔하거나 유출된 비밀번호 차단 목록. 저장소의 `password-blocklist.txt`를 `config`가 읽어 넘긴다
 */
class AdminPasswordPolicy(
    blocked: Set<String>,
) {
    private val blocked: Set<String> = blocked.map { it.lowercase(Locale.ROOT) }.toSet()

    // 정규화와 길이 계산은 InputNormalization으로만 한다 (REVIEW.md R-10).
    fun check(raw: String): PasswordRejection? {
        val normalized = InputNormalization.password(raw)
        val length = InputNormalization.codePointLength(normalized)
        return when {
            length < MIN_LENGTH -> PasswordRejection.TOO_SHORT
            length > MAX_LENGTH -> PasswordRejection.TOO_LONG
            normalized.lowercase(Locale.ROOT) in blocked -> PasswordRejection.BLOCKED
            else -> null
        }
    }

    companion object {
        const val MIN_LENGTH = 15
        const val MAX_LENGTH = 128
    }
}
