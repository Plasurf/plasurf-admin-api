package com.plasurf.adminapi.shared.token

/**
 * 이메일 일회용 링크(초대, 비밀번호 재설정)에 넣는 토큰. 형식과 해시는 [RandomToken]이다. 발급은 `account`(초대), 확인과 사용은
 * `auth`(링크 사전 확인, 초대 수락)라 두 도메인이 함께 쓰는 형식을 여기 둔다.
 * 근거: plasurf-docs design/data-model.md `admin_account_tokens.token_hash`("일회용 토큰의 고유 해시")
 */
object OneTimeToken {
    /** 형식이 맞지 않는 값은 저장소를 조회하지 않고 거절한다. */
    fun isWellFormed(value: String): Boolean = RandomToken.isWellFormed(value)

    /** 새 토큰. 원문은 메일 링크로만 내보내고 저장소에는 [IssuedOneTimeToken.hash]만 둔다. */
    fun generate(): IssuedOneTimeToken = RandomToken.newValue().let { IssuedOneTimeToken(it, hashOf(it)) }

    fun hashOf(value: String): ByteArray = RandomToken.hashOf(value)
}

/** 방금 만든 토큰 원문과 저장용 해시. 원문이 예외나 로그로 새지 않게 [toString]에서 가린다. */
class IssuedOneTimeToken(
    val value: String,
    val hash: ByteArray,
) {
    override fun toString(): String = "IssuedOneTimeToken(value=<hidden>)"
}
