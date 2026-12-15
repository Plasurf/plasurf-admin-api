package com.plasurf.adminapi.shared.token

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * 이메일 일회용 링크(초대, 비밀번호 재설정)에 넣는 무작위 토큰의 형식과 저장용 해시. 발급은 `account`(초대), 확인과 사용은
 * `auth`(링크 사전 확인, 초대 수락)라 두 도메인이 함께 쓰는 형식을 여기 둔다.
 * 근거: plasurf-docs design/data-model.md `admin_account_tokens.token_hash`("일회용 토큰의 고유 해시")
 *
 * 값은 `SecureRandom` 32바이트를 패딩 없는 base64url로 쓴 43자이고, 저장소에는 그 문자열의 SHA-256만 둔다. 계약에 형식이 없어
 * 관리자 세션 토큰(`auth/domain/AdminSessionToken`), plasurf-api `RandomToken`과 같은 방식으로 정했다. 256비트 무작위 값이라
 * 느린 해시나 HMAC 키가 더하는 것이 없고, 같은 입력이 늘 같은 해시라 고유 인덱스로 찾을 수 있다.
 */
object OneTimeToken {
    private const val BYTES = 32
    private const val LENGTH = 43
    private val random = SecureRandom()
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val BASE64URL = Regex("[A-Za-z0-9_-]{$LENGTH}")

    /** 형식이 맞지 않는 값은 저장소를 조회하지 않고 거절한다. */
    fun isWellFormed(value: String): Boolean = BASE64URL.matches(value)

    /** 새 토큰. 원문은 메일 링크로만 내보내고 저장소에는 [IssuedOneTimeToken.hash]만 둔다. */
    fun generate(): IssuedOneTimeToken {
        val value = encoder.encodeToString(ByteArray(BYTES).also(random::nextBytes))
        return IssuedOneTimeToken(value, hashOf(value))
    }

    fun hashOf(value: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
}

/** 방금 만든 토큰 원문과 저장용 해시. 원문이 예외나 로그로 새지 않게 [toString]에서 가린다. */
class IssuedOneTimeToken(
    val value: String,
    val hash: ByteArray,
) {
    override fun toString(): String = "IssuedOneTimeToken(value=<hidden>)"
}
