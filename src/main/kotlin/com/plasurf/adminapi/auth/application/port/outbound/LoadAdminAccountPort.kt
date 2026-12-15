package com.plasurf.adminapi.auth.application.port.outbound

import com.plasurf.adminapi.auth.domain.AdminAccount
import java.util.UUID

interface LoadAdminAccountPort {
    /** 계정과 지금 부여된(해제되지 않은) 역할. 캐시하지 않고 매번 저장소에서 읽는다 (AGENTS.md). */
    suspend fun loadWithCurrentRoles(adminId: UUID): AdminAccount?
}
