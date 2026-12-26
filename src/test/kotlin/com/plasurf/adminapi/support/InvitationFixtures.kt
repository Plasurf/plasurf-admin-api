package com.plasurf.adminapi.support

import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.jetbrains.exposed.v1.r2dbc.selectAll
import org.jetbrains.exposed.v1.r2dbc.transactions.suspendTransaction
import org.jetbrains.exposed.v1.r2dbc.update
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/** 관리자 초대 테스트가 DB 상태를 읽고 바꾸는 도구. 운영 코드의 테이블 정의와 따로 둔다. */
class InvitationFixtures(
    private val database: R2dbcDatabase = PostgresTestDatabase.owner,
) {
    suspend fun accountByEmail(email: String): StoredAccount? =
        suspendTransaction(db = database) {
            Accounts.selectAll().where { Accounts.email eq email }.toList().singleOrNull()?.let {
                StoredAccount(
                    id = it[Accounts.id],
                    status = it[Accounts.status],
                    passwordHash = it[Accounts.passwordHash],
                    lastInvitationTokenId = it[Accounts.lastInvitationTokenId],
                    deliveryStatus = it[Accounts.deliveryStatus],
                    deliveryUpdatedAt = it[Accounts.deliveryUpdatedAt]?.toInstant(),
                )
            }
        }

    suspend fun accountsWithEmail(email: String): Int =
        suspendTransaction(db = database) {
            Accounts
                .selectAll()
                .where { Accounts.email eq email }
                .toList()
                .size
        }

    /** 계정의 초대 링크. 발급 순서대로. */
    suspend fun invitationTokensOf(adminId: UUID): List<StoredToken> =
        suspendTransaction(db = database) {
            Tokens
                .selectAll()
                .where { (Tokens.adminAccountId eq adminId) and (Tokens.purpose eq "INVITATION") }
                .orderBy(Tokens.issuedAt to SortOrder.ASC)
                .toList()
                .map {
                    StoredToken(
                        id = it[Tokens.id],
                        tokenHash = it[Tokens.tokenHash],
                        issuedBy = it[Tokens.issuedByAdminId],
                        issuedAt = it[Tokens.issuedAt].toInstant(),
                        activatedAt = it[Tokens.activatedAt]?.toInstant(),
                        expiresAt = it[Tokens.expiresAt]?.toInstant(),
                        revokedAt = it[Tokens.revokedAt]?.toInstant(),
                    )
                }
        }

    /** 발송 상태를 직접 바꾼다(오래 남은 PENDING 재현). */
    suspend fun setDelivery(
        adminId: UUID,
        status: String,
        at: Instant,
    ) {
        suspendTransaction(db = database) {
            Accounts.update({ Accounts.id eq adminId }) {
                it[deliveryStatus] = status
                it[deliveryUpdatedAt] = at.atOffset(ZoneOffset.UTC)
            }
        }
    }

    /** 역할 해제 API를 거치지 않고 활성 역할을 모두 해제한다(링크 폐기 없이 발급자 권한만 없앤다). */
    suspend fun revokeAllRolesDirectly(adminId: UUID) {
        suspendTransaction(db = database) {
            Roles.update({ (Roles.adminAccountId eq adminId) and Roles.revokedAt.isNull() }) {
                it[revokedAt] = Instant.now().atOffset(ZoneOffset.UTC)
            }
        }
    }

    /** 수락 API를 거치지 않고 계정을 활성화한다(활성 계정의 남은 링크 재현). */
    suspend fun markActive(adminId: UUID) {
        suspendTransaction(db = database) {
            Accounts.update({ Accounts.id eq adminId }) { it[status] = "ACTIVE" }
        }
    }

    /** 시간이 지나 만료된 링크를 재현한다. */
    suspend fun setExpiresAt(
        tokenId: UUID,
        at: Instant,
    ) {
        suspendTransaction(db = database) {
            Tokens.update({ Tokens.id eq tokenId }) { it[expiresAt] = at.atOffset(ZoneOffset.UTC) }
        }
    }

    suspend fun consumedAt(tokenId: UUID): Instant? =
        suspendTransaction(db = database) {
            Tokens
                .selectAll()
                .where { Tokens.id eq tokenId }
                .toList()
                .single()[Tokens.consumedAt]
                ?.toInstant()
        }

    data class StoredAccount(
        val id: UUID,
        val status: String,
        val passwordHash: String,
        val lastInvitationTokenId: UUID?,
        val deliveryStatus: String?,
        val deliveryUpdatedAt: Instant?,
    )

    data class StoredToken(
        val id: UUID,
        val tokenHash: ByteArray,
        val issuedBy: UUID?,
        val issuedAt: Instant,
        val activatedAt: Instant?,
        val expiresAt: Instant?,
        val revokedAt: Instant?,
    )

    private object Accounts : Table("admin_accounts") {
        val id = javaUUID("id")
        val email = text("email")
        val status = text("status")
        val passwordHash = text("password_hash")
        val lastInvitationTokenId = javaUUID("last_invitation_token_id").nullable()
        val deliveryStatus = text("invitation_delivery_status").nullable()
        val deliveryUpdatedAt = timestampWithTimeZone("invitation_delivery_updated_at").nullable()
    }

    private object Tokens : Table("admin_account_tokens") {
        val id = javaUUID("id")
        val adminAccountId = javaUUID("admin_account_id")
        val purpose = text("purpose")
        val tokenHash = binary("token_hash")
        val issuedByAdminId = javaUUID("issued_by_admin_id").nullable()
        val issuedAt = timestampWithTimeZone("issued_at")
        val activatedAt = timestampWithTimeZone("activated_at").nullable()
        val expiresAt = timestampWithTimeZone("expires_at").nullable()
        val revokedAt = timestampWithTimeZone("revoked_at").nullable()
        val consumedAt = timestampWithTimeZone("consumed_at").nullable()
    }

    private object Roles : Table("admin_role_assignments") {
        val adminAccountId = javaUUID("admin_account_id")
        val revokedAt = timestampWithTimeZone("revoked_at").nullable()
    }
}
