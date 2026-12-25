package com.plasurf.adminapi.auth.domain

import com.plasurf.adminapi.shared.token.RandomToken

/**
 * 관리자 세션 쿠키에 담는 토큰. 형식과 해시는 [RandomToken]이다.
 * 저장소에는 해시만 두고 고유 인덱스(`admin_sessions.session_token_hash`)로 찾는다.
 */
object AdminSessionToken {
    /** 형식이 맞지 않는 값은 저장소를 조회하지 않고 거절한다. */
    fun isWellFormed(value: String): Boolean = RandomToken.isWellFormed(value)

    /** 새 세션 토큰. 원문은 쿠키로만 내보내고 저장소에는 [IssuedSessionToken.hash]만 둔다. */
    fun generate(): IssuedSessionToken = RandomToken.newValue().let { IssuedSessionToken(it, hashOf(it)) }

    fun hashOf(value: String): ByteArray = RandomToken.hashOf(value)
}

/** 방금 만든 세션 토큰 원문과 저장용 해시. */
class IssuedSessionToken(
    val value: String,
    val hash: ByteArray,
) {
    // 원문이 예외나 로그로 새지 않게 가린다 (docs/conventions.md "인증과 요청 출처").
    override fun toString(): String = "IssuedSessionToken(value=<hidden>)"
}
