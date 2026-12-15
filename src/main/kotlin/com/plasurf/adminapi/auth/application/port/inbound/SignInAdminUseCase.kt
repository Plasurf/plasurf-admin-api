package com.plasurf.adminapi.auth.application.port.inbound

import com.plasurf.adminapi.auth.domain.AuthenticatedAdmin
import com.plasurf.adminapi.auth.domain.SourceAddress

/**
 * 관리자 이메일과 비밀번호로 새 세션을 연다.
 * 근거: plasurf-docs design/api/admin.md "관리자 로그인", design/authentication.md "로그인 실패 제한"
 */
interface SignInAdminUseCase {
    /**
     * @throws com.plasurf.adminapi.auth.domain.InvalidCredentialsException 자격 증명이 틀렸거나 계정이 `ACTIVE`가 아닐 때
     * @throws com.plasurf.adminapi.auth.domain.LoginRateLimitedException 이메일이나 출처가 차단 중이거나 동시 로그인 자리가 없을 때
     */
    suspend fun signIn(command: SignInAdminCommand): SignInAdminResult
}

/**
 * @property email [com.plasurf.adminapi.shared.domain.InputNormalization.email]로 정리한 이메일
 * @property password 받은 그대로의 비밀번호. 정규화는 유스케이스가 한다.
 * @property source 로그인 실패 집계에 쓰는 접속 출처
 */
class SignInAdminCommand(
    val email: String,
    val password: String,
    val source: SourceAddress,
) {
    override fun toString(): String = "SignInAdminCommand(email=<hidden>, password=<hidden>)"
}

/** @property sessionToken 쿠키로 내보낼 세션 토큰 원문 */
class SignInAdminResult(
    val sessionToken: String,
    val admin: AuthenticatedAdmin,
) {
    override fun toString(): String = "SignInAdminResult(sessionToken=<hidden>, admin=$admin)"
}
