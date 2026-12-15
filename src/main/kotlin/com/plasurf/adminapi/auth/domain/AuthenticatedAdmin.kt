package com.plasurf.adminapi.auth.domain

import java.time.Instant
import java.util.UUID

/** 세션 확인을 통과한 요청의 관리자. 요청마다 저장소에서 새로 읽은 계정 상태와 현재 역할이다. */
data class AuthenticatedAdmin(
    val sessionId: UUID,
    val adminId: UUID,
    val email: String,
    val roles: Set<AdminRole>,
    val expiresAt: Instant,
) {
    // 보안 컨텍스트의 principal이라 프레임워크 로그에 찍힐 수 있다. 이메일은 뺀다 (docs/conventions.md "로그").
    override fun toString(): String = "AuthenticatedAdmin(sessionId=$sessionId, adminId=$adminId, roles=$roles)"
}
