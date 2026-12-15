package com.plasurf.adminapi.shared.auth

import java.time.Instant
import java.util.UUID

/**
 * 세션 확인을 통과한 요청의 관리자. 요청마다 저장소에서 새로 읽은 계정 상태와 현재 역할이다.
 *
 * 소유는 auth다. 만드는 곳은 auth(세션 확인, 로그인)뿐이고, 다른 도메인은 행위자와 역할 판정에 쓴다.
 * 다른 도메인의 `domain` 계층까지 역할이 필요해 `shared/auth`에 둔다 (docs/architecture.md "shared").
 */
data class AuthenticatedAdmin(
    val sessionId: UUID,
    val adminId: UUID,
    val email: String,
    val roles: Set<AdminRole>,
    val expiresAt: Instant,
) {
    /** 유스케이스 첫머리에서 부른다. 권한이 없으면 [AdminPermissionDeniedException](`403 FORBIDDEN`)이다. */
    fun requirePermission(permission: AdminPermission) {
        if (!permission.isGrantedTo(roles)) throw AdminPermissionDeniedException()
    }

    // 보안 컨텍스트의 principal이라 프레임워크 로그에 찍힐 수 있다. 이메일은 뺀다 (docs/conventions.md "로그").
    override fun toString(): String = "AuthenticatedAdmin(sessionId=$sessionId, adminId=$adminId, roles=$roles)"
}
