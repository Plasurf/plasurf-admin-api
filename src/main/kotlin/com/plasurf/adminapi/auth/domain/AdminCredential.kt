package com.plasurf.adminapi.auth.domain

import java.util.UUID

/** 로그인에서 비밀번호를 확인할 계정 정보. 해시는 매개변수를 포함한 Argon2id 인코딩 문자열이다. */
data class AdminCredential(
    val adminId: UUID,
    val passwordHash: String,
    val status: AdminAccountStatus,
) {
    // 해시도 비밀번호 추측에 쓰일 수 있어 찍지 않는다.
    override fun toString(): String = "AdminCredential(adminId=$adminId, status=$status)"
}
