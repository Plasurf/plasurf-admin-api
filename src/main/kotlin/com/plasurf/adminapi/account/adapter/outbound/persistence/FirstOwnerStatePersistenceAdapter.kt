package com.plasurf.adminapi.account.adapter.outbound.persistence

import com.plasurf.adminapi.account.application.port.outbound.LoadFirstOwnerStatePort
import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.shared.time.toUtcOffset
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.lowerCase
import org.jetbrains.exposed.v1.core.statements.StatementType
import org.jetbrains.exposed.v1.r2dbc.select
import org.jetbrains.exposed.v1.r2dbc.transactions.TransactionManager
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.UUID

/** 최초 OWNER 발급이 볼 상태. 근거: plasurf-docs design/data-model.md `admin_role_assignments`, `admin_account_tokens` */
@Component
class FirstOwnerStatePersistenceAdapter : LoadFirstOwnerStatePort {
    override suspend fun lockIssuance() {
        TransactionManager
            .current()
            .exec(
                "SELECT 1 FROM (SELECT pg_advisory_xact_lock(hashtextextended('first-owner-issuance', 0))) l",
                explicitStatementType = StatementType.SELECT,
            ) { it.get(0) }
            ?.toList()
    }

    override suspend fun activeOwnerId(): UUID? =
        AccountRoleAssignmentsTable
            .select(AccountRoleAssignmentsTable.adminAccountId)
            .where {
                (AccountRoleAssignmentsTable.roleCode eq AdminRole.OWNER.name) and AccountRoleAssignmentsTable.revokedAt.isNull()
            }.firstOrNull()
            ?.get(AccountRoleAssignmentsTable.adminAccountId)

    // 고유 인덱스(uq_admin_accounts_email)와 같은 lower(email)로 찾는다.
    override suspend fun accountIdOf(email: String): UUID? =
        AccountAdminsTable
            .select(AccountAdminsTable.id)
            .where { AccountAdminsTable.email.lowerCase() eq email }
            .firstOrNull()
            ?.get(AccountAdminsTable.id)

    override suspend fun hasUsableInvitation(
        adminId: UUID,
        now: Instant,
    ): Boolean =
        AccountTokensTable
            .select(AccountTokensTable.id)
            .where {
                (AccountTokensTable.adminAccountId eq adminId) and
                    (AccountTokensTable.purpose eq INVITATION) and
                    AccountTokensTable.activatedAt.isNotNull() and
                    AccountTokensTable.consumedAt.isNull() and
                    AccountTokensTable.revokedAt.isNull() and
                    (AccountTokensTable.expiresAt greater now.toUtcOffset())
            }.firstOrNull() != null

    private companion object {
        const val INVITATION = "INVITATION"
    }
}
