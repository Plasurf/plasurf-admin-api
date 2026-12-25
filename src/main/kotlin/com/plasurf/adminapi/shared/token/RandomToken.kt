package com.plasurf.adminapi.shared.token

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * 추측할 수 없는 무작위 토큰의 형식과 저장용 해시. 세션 토큰(`auth/domain/AdminSessionToken`)과 이메일 일회용 링크([OneTimeToken])가
 * 함께 쓴다. 용도가 다른 토큰을 섞어 쓰지 않도록 기능 코드는 이 객체가 아니라 용도별 객체를 쓴다.
 *
 * 값은 `SecureRandom` 32바이트를 패딩 없는 base64url로 쓴 43자이고, 저장소에는 그 문자열의 SHA-256만 둔다.
 * 256비트 무작위 값은 해시로 원문을 찾을 수 없어 느린 해시나 HMAC 키가 더하는 것이 없고, 같은 입력이 늘 같은 해시라
 * 고유 인덱스로 찾을 수 있다. 계약에 형식이 없어 plasurf-api `RandomToken`과 같은 방식으로 정했다.
 */
object RandomToken {
    private const val BYTES = 32
    private const val LENGTH = 43
    private val random = SecureRandom()
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val BASE64URL = Regex("[A-Za-z0-9_-]{$LENGTH}")

    fun isWellFormed(value: String): Boolean = BASE64URL.matches(value)

    fun newValue(): String = encoder.encodeToString(ByteArray(BYTES).also(random::nextBytes))

    fun hashOf(value: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
}
