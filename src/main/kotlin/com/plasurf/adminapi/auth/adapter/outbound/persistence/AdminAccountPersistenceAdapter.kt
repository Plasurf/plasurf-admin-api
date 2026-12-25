package com.plasurf.adminapi.auth.adapter.outbound.persistence

import com.plasurf.adminapi.auth.application.port.outbound.LoadAdminAccountPort
import com.plasurf.adminapi.auth.application.port.outbound.LoadAdminCredentialPort
import com.plasurf.adminapi.auth.domain.AdminAccount
import com.plasurf.adminapi.auth.domain.AdminAccountStatus
import com.plasurf.adminapi.auth.domain.AdminCredential
import com.plasurf.adminapi.shared.auth.AdminRole
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.lowerCase
import org.jetbrains.exposed.v1.r2dbc.select
import org.jetbrains.exposed.v1.r2dbc.selectAll
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.util.UUID

@Component
class AdminAccountPersistenceAdapter :
    LoadAdminAccountPort,
    LoadAdminCredentialPort {
    // 이메일 고유 인덱스가 lower(email)이라 같은 식으로 찾아야 인덱스를 쓴다 (plasurf-infra V8 uq_admin_accounts_email).
    override suspend fun loadByEmail(email: String): AdminCredential? =
        AdminAccountsTable
            .select(AdminAccountsTable.id, AdminAccountsTable.passwordHash, AdminAccountsTable.status)
            .where { AdminAccountsTable.email.lowerCase() eq email }
            .firstOrNull()
            ?.let { row ->
                AdminCredential(
                    adminId = row[AdminAccountsTable.id],
                    passwordHash = row[AdminAccountsTable.passwordHash],
                    status = AdminAccountStatus.valueOf(row[AdminAccountsTable.status]),
                )
            }

    // 기다리는 동안 다른 트랜잭션이 바꾼 행은 PostgreSQL이 잠근 뒤 새 값으로 WHERE를 다시 본다(READ COMMITTED).
    override suspend fun lockUnchanged(credential: AdminCredential): Boolean =
        AdminAccountsTable
            .select(AdminAccountsTable.id)
            .where {
                (AdminAccountsTable.id eq credential.adminId) and
                    (AdminAccountsTable.passwordHash eq credential.passwordHash) and
                    (AdminAccountsTable.status eq credential.status.name)
            }.forUpdate()
            .firstOrNull() != null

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
