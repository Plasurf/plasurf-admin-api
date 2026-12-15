package com.plasurf.adminapi.auth.domain

import java.security.MessageDigest

/**
 * 관리자 세션 쿠키에 담는 무작위 토큰의 형식과 저장용 해시.
 *
 * 값은 `SecureRandom` 32바이트를 패딩 없는 base64url로 쓴 43자이고, 저장소에는 그 문자열의 SHA-256만 둔다.
 * 256비트 무작위 값은 해시로 원문을 찾을 수 없어 느린 해시나 HMAC 키가 더하는 것이 없고, 같은 입력이 늘 같은 해시라
 * 고유 인덱스(`admin_sessions.session_token_hash`)로 찾을 수 있다.
 * 계약에 형식이 없어 plasurf-api `RandomToken`과 같은 방식으로 정했다.
 */
object AdminSessionToken {
    private const val LENGTH = 43
    private val BASE64URL = Regex("[A-Za-z0-9_-]{$LENGTH}")

    /** 형식이 맞지 않는 값은 저장소를 조회하지 않고 거절한다. */
    fun isWellFormed(value: String): Boolean = BASE64URL.matches(value)

    fun hashOf(value: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
}
