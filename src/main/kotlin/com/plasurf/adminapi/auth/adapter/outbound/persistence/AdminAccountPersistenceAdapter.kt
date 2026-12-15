package com.plasurf.adminapi.auth.adapter.outbound.persistence

import com.plasurf.adminapi.auth.application.port.outbound.LoadAdminAccountPort
import com.plasurf.adminapi.auth.domain.AdminAccount
import com.plasurf.adminapi.auth.domain.AdminAccountStatus
import com.plasurf.adminapi.auth.domain.AdminRole
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.r2dbc.select
import org.jetbrains.exposed.v1.r2dbc.selectAll
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.util.UUID

@Component
class AdminAccountPersistenceAdapter : LoadAdminAccountPort {
    override suspend fun loadWithCurrentRoles(adminId: UUID): AdminAccount? {
        val account =
            AdminAccountsTable
                .selectAll()
                .where { AdminAccountsTable.id eq adminId }
                .firstOrNull() ?: return null
        val roleCodes =
            AdminRoleAssignmentsTable
                .select(AdminRoleAssignmentsTable.roleCode)
                .where { (AdminRoleAssignmentsTable.adminAccountId eq adminId) and AdminRoleAssignmentsTable.revokedAt.isNull() }
                .toList()
                .map { it[AdminRoleAssignmentsTable.roleCode] }
        return AdminAccount(
            id = account[AdminAccountsTable.id],
            email = account[AdminAccountsTable.email],
            status = AdminAccountStatus.valueOf(account[AdminAccountsTable.status]),
            roles = roleCodes.mapNotNull(::roleOf).toSet(),
        )
    }

    // 계약의 roleCodes는 OWNER, SUPERADMIN뿐이다. admin_roles에 다른 코드가 생겨도 권한으로 인정하지 않고 응답에도 넣지 않는다.
    private fun roleOf(code: String): AdminRole? =
        AdminRole.entries.firstOrNull { it.name == code }
            ?: null.also { log.warn("알 수 없는 관리자 역할 코드 {}를 무시함", code) }

    private companion object {
        val log = LoggerFactory.getLogger(AdminAccountPersistenceAdapter::class.java)
    }
}
