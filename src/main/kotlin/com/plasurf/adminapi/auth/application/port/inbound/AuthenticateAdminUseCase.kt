package com.plasurf.adminapi.auth.application.port.inbound

import com.plasurf.adminapi.shared.auth.AuthenticatedAdmin

/**
 * 세션 쿠키의 토큰으로 관리자를 확인하고, 통과하면 유휴 만료를 늦춘다.
 * 근거: plasurf-docs design/authentication.md "관리자 인증과 접근 복구"
 */
interface AuthenticateAdminUseCase {
    /** 세션이 없거나, 폐기·만료됐거나, 계정이 `ACTIVE`가 아니면 `null`. 이유는 구분해 알리지 않는다. */
    suspend fun authenticate(sessionToken: String): AuthenticatedAdmin?
}
