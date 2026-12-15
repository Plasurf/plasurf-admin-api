package com.plasurf.adminapi.account.application.port.inbound

import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.shared.auth.AuthenticatedAdmin
import java.util.UUID

/** `PUT /admins/{adminId}/roles/{roleCode}`. 이미 가진 역할이면 바꾸지 않고 감사 이벤트도 남기지 않는다. */
interface GrantAdminRoleUseCase {
    suspend fun grant(command: ChangeAdminRoleCommand)
}

/** `DELETE /admins/{adminId}/roles/{roleCode}`. 갖지 않은 역할이면 바꾸지 않고 감사 이벤트도 남기지 않는다. */
interface RevokeAdminRoleUseCase {
    suspend fun revoke(command: ChangeAdminRoleCommand)
}

data class ChangeAdminRoleCommand(
    val actor: AuthenticatedAdmin,
    val adminId: UUID,
    val role: AdminRole,
)
