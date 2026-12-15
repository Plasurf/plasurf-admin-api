package com.plasurf.adminapi.auth.application.port.inbound

import java.util.UUID

/** 현재 관리자 세션을 폐기한다. 근거: plasurf-docs design/api/admin.md "관리자 로그아웃" */
interface SignOutAdminUseCase {
    suspend fun signOut(sessionId: UUID)
}
