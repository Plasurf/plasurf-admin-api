package com.plasurf.adminapi.account.adapter.outbound.persistence

import com.plasurf.adminapi.account.application.port.outbound.AdminInvitationsPort
import com.plasurf.adminapi.account.application.port.outbound.InvitationTarget
import com.plasurf.adminapi.account.domain.AdminAccountStatus
import com.plasurf.adminapi.account.domain.InvitationAttempt
import com.plasurf.adminapi.account.domain.InvitationDelivery
import com.plasurf.adminapi.account.domain.InvitationDeliveryStatus
import com.plasurf.adminapi.shared.time.toUtcOffset
import kotlinx.coroutines.flow.firstOrNull
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.r2dbc.insert
import org.jetbrains.exposed.v1.r2dbc.insertIgnore
import org.jetbrains.exposed.v1.r2dbc.select
import org.jetbrains.exposed.v1.r2dbc.selectAll
import org.jetbrains.exposed.v1.r2dbc.update
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.UUID

/**
 * 관리자 초대 쓰기. 호출하는 유스케이스가 연 트랜잭션 안에서 돌고, 계정 행은 호출하는 쪽이 먼저 잠근다.
 * 근거: plasurf-docs design/data-model.md `admin_accounts`, `admin_account_tokens`, plasurf-infra V8 `uq_admin_accounts_email`,
 * `uq_admin_active_invitation`
 */
@Component
class AdminInvitationPersistenceAdapter : AdminInvitationsPort {
    // 이메일 고유 인덱스는 lower(email)이다. 같은 이메일의 동시 초대도 한쪽만 들어가고 다른 쪽은 false다.
    // 다른 고유 제약은 무작위 PK뿐이라 충돌은 이메일 중복을 뜻한다.
    override suspend fun createInvitedAccount(
        adminId: UUID,
        email: String,
        passwordHash: String,
        at: Instant,
    ): Boolean =
        AccountAdminsTable
            .insertIgnore {
                it[id] = adminId
                it[AccountAdminsTable.email] = email
                it[AccountAdminsTable.passwordHash] = passwordHash
                it[status] = AdminAccountStatus.INVITED.name
                it[createdAt] = at.toUtcOffset()
                it[updatedAt] = at.toUtcOffset()
            }.insertedCount == 1

    override suspend fun targetOf(adminId: UUID): InvitationTarget? =
        AccountAdminsTable
            .select(AccountAdminsTable.email, AccountAdminsTable.status)
            .where { AccountAdminsTable.id eq adminId }
            .firstOrNull()
            ?.let { InvitationTarget(it[AccountAdminsTable.email], AdminAccountStatus.valueOf(it[AccountAdminsTable.status])) }

    override suspend fun startAttempt(
        adminId: UUID,
        attemptId: UUID,
        tokenHash: ByteArray,
        issuedBy: UUID?,
        at: Instant,
    ) {
        // "새 초대 시도는 계정 행을 잠근 상태에서 이전 미활성 시도를 폐기하고 최신 시도로 등록한다"(data-model).
        // 이미 활성화한 링크는 새 링크의 접수가 확인될 때 폐기한다(실패·미확인이면 원래 만료 시각까지 쓸 수 있다).
        AccountTokensTable.update({
            (AccountTokensTable.adminAccountId eq adminId) and
                (AccountTokensTable.purpose eq INVITATION) and
                AccountTokensTable.activatedAt.isNull() and
                AccountTokensTable.consumedAt.isNull() and
                AccountTokensTable.revokedAt.isNull()
        }) { it[revokedAt] = at.toUtcOffset() }
        AccountTokensTable.insert {
            it[id] = attemptId
            it[adminAccountId] = adminId
            it[purpose] = INVITATION
            it[AccountTokensTable.tokenHash] = tokenHash
            it[issuedByAdminId] = issuedBy
            it[issuedAt] = at.toUtcOffset()
        }
        AccountAdminsTable.update({ AccountAdminsTable.id eq adminId }) {
            it[lastInvitationTokenId] = attemptId
            it[invitationDeliveryStatus] = InvitationDeliveryStatus.PENDING.name
            it[invitationDeliveryUpdatedAt] = at.toUtcOffset()
            it[updatedAt] = at.toUtcOffset()
        }
    }

    override suspend fun attemptOf(adminId: UUID): InvitationAttempt? {
        val account =
            AccountAdminsTable
                .selectAll()
                .where { AccountAdminsTable.id eq adminId }
                .firstOrNull() ?: return null
        val attemptId = account[AccountAdminsTable.lastInvitationTokenId]
        val token =
            attemptId?.let { id ->
                AccountTokensTable
                    .select(AccountTokensTable.issuedAt, AccountTokensTable.revokedAt)
                    .where { (AccountTokensTable.id eq id) and (AccountTokensTable.adminAccountId eq adminId) }
                    .firstOrNull()
            }
        val deliveryStatus = account[AccountAdminsTable.invitationDeliveryStatus]
        val deliveryAt = account[AccountAdminsTable.invitationDeliveryUpdatedAt]
        return InvitationAttempt(
            accountStatus = AdminAccountStatus.valueOf(account[AccountAdminsTable.status]),
            lastAttemptId = attemptId,
            attemptIssuedAt = token?.get(AccountTokensTable.issuedAt)?.toInstant(),
            // 링크가 정리돼 없으면 활성화할 수 없다.
            attemptRevoked = token == null || token[AccountTokensTable.revokedAt] != null,
            delivery =
                if (deliveryStatus != null && deliveryAt != null) {
                    InvitationDelivery(InvitationDeliveryStatus.valueOf(deliveryStatus), deliveryAt.toInstant())
                } else {
                    null
                },
        )
    }

    override suspend fun activate(
        adminId: UUID,
        attemptId: UUID,
        at: Instant,
        expiresAt: Instant,
    ) {
        // 계정마다 활성 초대 링크는 하나다(uq_admin_active_invitation). 이전 활성 링크를 먼저 폐기한다.
        AccountTokensTable.update({
            (AccountTokensTable.adminAccountId eq adminId) and
                (AccountTokensTable.purpose eq INVITATION) and
                (AccountTokensTable.id neq attemptId) and
                AccountTokensTable.activatedAt.isNotNull() and
                AccountTokensTable.consumedAt.isNull() and
                AccountTokensTable.revokedAt.isNull()
        }) { it[revokedAt] = at.toUtcOffset() }
        val activated =
            AccountTokensTable.update({
                (AccountTokensTable.id eq attemptId) and
                    AccountTokensTable.activatedAt.isNull() and
                    AccountTokensTable.consumedAt.isNull() and
                    AccountTokensTable.revokedAt.isNull()
            }) {
                it[activatedAt] = at.toUtcOffset()
                it[AccountTokensTable.expiresAt] = expiresAt.toUtcOffset()
            }
        // 계정 행을 잠근 채 폐기되지 않은 것을 확인한 시도다. 어긋나면 커밋하지 않고 실패한다.
        check(activated == 1) { "초대 시도 $attemptId 를 활성화하지 못함" }
    }

    override suspend fun recordDelivery(
        adminId: UUID,
        status: InvitationDeliveryStatus,
        at: Instant,
    ) {
        AccountAdminsTable.update({ AccountAdminsTable.id eq adminId }) {
            it[invitationDeliveryStatus] = status.name
            it[invitationDeliveryUpdatedAt] = at.toUtcOffset()
            it[updatedAt] = at.toUtcOffset()
        }
    }

    private companion object {
        const val INVITATION = "INVITATION"
    }
}
