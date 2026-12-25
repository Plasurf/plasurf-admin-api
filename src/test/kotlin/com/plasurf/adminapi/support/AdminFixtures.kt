package com.plasurf.adminapi.support

import com.plasurf.adminapi.auth.adapter.outbound.crypto.Argon2PasswordHashAdapter
import com.plasurf.adminapi.auth.adapter.outbound.persistence.AdminAccountsTable
import com.plasurf.adminapi.auth.adapter.outbound.persistence.AdminRoleAssignmentsTable
import com.plasurf.adminapi.auth.adapter.outbound.persistence.AdminSessionsTable
import com.plasurf.adminapi.auth.adapter.outbound.persistence.LoginThrottlesTable
import com.plasurf.adminapi.auth.domain.AdminAccountStatus
import com.plasurf.adminapi.auth.domain.AdminSessionToken
import com.plasurf.adminapi.shared.auth.AdminRole
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.TextColumnType
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.jetbrains.exposed.v1.r2dbc.insert
import org.jetbrains.exposed.v1.r2dbc.insertIgnore
import org.jetbrains.exposed.v1.r2dbc.select
import org.jetbrains.exposed.v1.r2dbc.selectAll
import org.jetbrains.exposed.v1.r2dbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.r2dbc.transactions.suspendTransaction
import org.jetbrains.exposed.v1.r2dbc.update
import java.security.SecureRandom
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.UUID

/**
 * DB 테스트용 관리자 계정·역할·세션. 초대와 최초 OWNER 발급을 거치지 않고 직접 넣는다 (docs/conventions.md "테스트").
 *
 * 테스트끼리 DB를 함께 쓰므로 계정마다 고유 ID·이메일을 만든다. 활성 OWNER는 전체에서 하나만 허용되므로
 * (`uq_admin_owner_active`) OWNER는 해제된 이력으로만 넣는다.
 */
class AdminFixtures(
    private val database: R2dbcDatabase = PostgresTestDatabase.owner,
) {
    suspend fun createAdmin(
        status: AdminAccountStatus = AdminAccountStatus.ACTIVE,
        activeRoles: Set<AdminRole> = setOf(AdminRole.SUPERADMIN),
        revokedRoles: Set<AdminRole> = emptySet(),
        password: String? = null,
        emailLocalPart: String = "admin",
        createdAt: Instant = Instant.now().minusSeconds(3600),
        invitationDelivery: Pair<String, Instant>? = null,
    ): CreatedAdmin {
        require(AdminRole.OWNER !in activeRoles) { "활성 OWNER는 DB 전체에서 하나뿐이라 테스트끼리 충돌한다" }
        val id = UUID.randomUUID()
        val email = "$emailLocalPart-$id@example.com"
        val at = createdAt.truncatedTo(ChronoUnit.MICROS).utc()
        val passwordHash = password?.let { passwords.hash(it) } ?: "fixture-not-a-hash"
        suspendTransaction(db = database) {
            AdminRole.entries.forEach { role ->
                AdminRolesTable.insertIgnore {
                    it[code] = role.name
                    it[name] = role.name
                    it[AdminRolesTable.createdAt] = at
                }
            }
            AdminAccountsTable.insert {
                it[AdminAccountsTable.id] = id
                it[AdminAccountsTable.email] = email
                it[AdminAccountsTable.passwordHash] = passwordHash
                it[AdminAccountsTable.status] = status.name
                it[AdminAccountsTable.createdAt] = at
                it[updatedAt] = at
                it[activatedAt] = at.takeIf { status == AdminAccountStatus.ACTIVE }
            }
            invitationDelivery?.let { (deliveryStatus, updatedAt) ->
                AdminDeliveryTable.update({ AdminDeliveryTable.id eq id }) {
                    it[AdminDeliveryTable.status] = deliveryStatus
                    it[AdminDeliveryTable.updatedAt] = updatedAt.utc()
                }
            }
            (activeRoles.map { it to null } + revokedRoles.map { it to at }).forEach { (role, revokedAt) ->
                AdminRoleAssignmentsTable.insert {
                    it[AdminRoleAssignmentsTable.id] = UUID.randomUUID()
                    it[adminAccountId] = id
                    it[roleCode] = role.name
                    it[grantedAt] = at
                    it[AdminRoleAssignmentsTable.revokedAt] = revokedAt
                }
            }
        }
        return CreatedAdmin(id, email)
    }

    /** 역할 부여 이력 한 건. 활성 OWNER는 DB 전체에서 하나뿐이라 OWNER는 해제된 이력으로만 넣는다. */
    suspend fun grantRole(
        adminId: UUID,
        role: AdminRole,
        grantedAt: Instant,
        grantedBy: UUID? = null,
        revokedAt: Instant? = null,
        revokedBy: UUID? = null,
    ): UUID {
        require(role != AdminRole.OWNER || revokedAt != null) { "활성 OWNER는 DB 전체에서 하나뿐이라 테스트끼리 충돌한다" }
        val id = UUID.randomUUID()
        suspendTransaction(db = database) {
            AdminRoleAssignmentsTable.insert {
                it[AdminRoleAssignmentsTable.id] = id
                it[adminAccountId] = adminId
                it[roleCode] = role.name
                it[grantedByAdminId] = grantedBy
                it[AdminRoleAssignmentsTable.grantedAt] = grantedAt.utc()
                it[revokedByAdminId] = revokedBy
                it[AdminRoleAssignmentsTable.revokedAt] = revokedAt?.utc()
            }
        }
        return id
    }

    /**
     * 계약에 없는 역할 코드로 활성 역할 한 건을 넣는다. `admin_roles` 코드는 늘어날 수 있어(data-model "최초 OWNER, SUPERADMIN")
     * 응답이 그런 코드를 어떻게 다루는지 확인할 때 쓴다.
     */
    suspend fun grantUnknownRole(
        adminId: UUID,
        code: String,
        grantedAt: Instant,
    ): UUID {
        val id = UUID.randomUUID()
        suspendTransaction(db = database) {
            AdminRolesTable.insertIgnore {
                it[AdminRolesTable.code] = code
                it[name] = code
                it[AdminRolesTable.createdAt] = grantedAt.utc()
            }
            AdminRoleAssignmentsTable.insert {
                it[AdminRoleAssignmentsTable.id] = id
                it[adminAccountId] = adminId
                it[roleCode] = code
                it[AdminRoleAssignmentsTable.grantedAt] = grantedAt.utc()
            }
        }
        return id
    }

    /** 초대 링크 한 건. 활성화 전이면 [activatedAt]과 [expiresAt]을 비운다. */
    suspend fun createInvitationLink(
        adminId: UUID,
        issuedAt: Instant,
        activatedAt: Instant?,
        expiresAt: Instant?,
        issuedBy: UUID?,
        consumedAt: Instant? = null,
        revokedAt: Instant? = null,
        tokenHash: ByteArray = ByteArray(32).also(random::nextBytes),
    ): UUID {
        val id = UUID.randomUUID()
        suspendTransaction(db = database) {
            AdminTokensTable.insert {
                it[AdminTokensTable.id] = id
                it[adminAccountId] = adminId
                it[purpose] = "INVITATION"
                it[AdminTokensTable.tokenHash] = tokenHash
                it[issuedByAdminId] = issuedBy
                it[AdminTokensTable.issuedAt] = issuedAt.utc()
                it[AdminTokensTable.expiresAt] = expiresAt?.utc()
                it[AdminTokensTable.activatedAt] = activatedAt?.utc()
                it[AdminTokensTable.consumedAt] = consumedAt?.utc()
                it[AdminTokensTable.revokedAt] = revokedAt?.utc()
            }
        }
        return id
    }

    /**
     * DB 전체에 하나뿐인 활성 OWNER 계정. 없으면 만들고 있으면 그 계정을 쓴다. OWNER 말고 다른 역할은 넣지 않는다.
     * 여러 테스트가 같은 계정을 쓰므로 OWNER 계정의 다른 역할(SUPERADMIN)은 테스트마다 필요한 상태로 맞춘다.
     */
    suspend fun activeOwner(): CreatedAdmin {
        val existing =
            suspendTransaction(db = database) {
                AdminRoleAssignmentsTable
                    .select(AdminRoleAssignmentsTable.adminAccountId)
                    .where {
                        (AdminRoleAssignmentsTable.roleCode eq AdminRole.OWNER.name) and AdminRoleAssignmentsTable.revokedAt.isNull()
                    }.toList()
                    .singleOrNull()
                    ?.get(AdminRoleAssignmentsTable.adminAccountId)
                    ?.let { ownerId ->
                        val email =
                            AdminAccountsTable
                                .select(AdminAccountsTable.email)
                                .where { AdminAccountsTable.id eq ownerId }
                                .single()[AdminAccountsTable.email]
                        CreatedAdmin(ownerId, email)
                    }
            }
        if (existing != null) return existing
        val owner = createAdmin(activeRoles = emptySet(), emailLocalPart = "owner")
        suspendTransaction(db = database) {
            AdminRoleAssignmentsTable.insert {
                it[AdminRoleAssignmentsTable.id] = UUID.randomUUID()
                it[adminAccountId] = owner.id
                it[roleCode] = AdminRole.OWNER.name
                it[grantedAt] =
                    Instant
                        .now()
                        .minusSeconds(3600)
                        .truncatedTo(ChronoUnit.MICROS)
                        .utc()
            }
        }
        return owner
    }

    /** 계정의 역할 부여·해제 이력 전체. */
    suspend fun roleAssignmentsOf(adminId: UUID): List<StoredAssignment> =
        suspendTransaction(db = database) {
            AdminRoleAssignmentsTable
                .selectAll()
                .where { AdminRoleAssignmentsTable.adminAccountId eq adminId }
                .toList()
                .map {
                    StoredAssignment(
                        id = it[AdminRoleAssignmentsTable.id],
                        roleCode = it[AdminRoleAssignmentsTable.roleCode],
                        grantedBy = it[AdminRoleAssignmentsTable.grantedByAdminId],
                        grantedAt = it[AdminRoleAssignmentsTable.grantedAt].toInstant(),
                        revokedBy = it[AdminRoleAssignmentsTable.revokedByAdminId],
                        revokedAt = it[AdminRoleAssignmentsTable.revokedAt]?.toInstant(),
                    )
                }
        }

    suspend fun tokenRevokedAt(tokenId: UUID): Instant? =
        suspendTransaction(db = database) {
            AdminTokensTable
                .select(AdminTokensTable.revokedAt)
                .where { AdminTokensTable.id eq tokenId }
                .single()[AdminTokensTable.revokedAt]
                ?.toInstant()
        }

    /** 대상 관리자 계정에 대해 남긴 감사 이벤트. payload는 JSON 문자열이다. */
    suspend fun auditEventsFor(adminId: UUID): List<StoredAuditEvent> =
        suspendTransaction(db = database) {
            TransactionManager
                .current()
                .exec(
                    "SELECT event_type, payload::text, occurred_at FROM audit_outbox " +
                        "WHERE payload->'target'->>'id' = ? ORDER BY occurred_at",
                    listOf(TextColumnType() to adminId.toString()),
                ) { row ->
                    StoredAuditEvent(
                        type = row.get(0, String::class.java)!!,
                        payload = row.get(1, String::class.java)!!,
                        occurredAt = row.get(2, OffsetDateTime::class.java)!!.toInstant(),
                    )
                }?.toList()
                .orEmpty()
                .filterNotNull()
        }

    /** 방금 로그인한 것과 같은 유효한 세션(유휴 30분, 최대 8시간)의 토큰 원문. 세션 상태가 관심사가 아닌 API 테스트가 쓴다. */
    fun sessionOf(adminId: UUID): String {
        val now = Instant.now().truncatedTo(ChronoUnit.MICROS)
        return runBlocking { createSession(adminId, now, now.plus(Duration.ofMinutes(30)), now.plus(Duration.ofHours(8))).token }
    }

    /** 세션 행을 넣고 브라우저에 줄 토큰 원문을 돌려준다. */
    suspend fun createSession(
        adminId: UUID,
        lastSeenAt: Instant,
        idleExpiresAt: Instant,
        expiresAt: Instant,
        revokedAt: Instant? = null,
    ): CreatedSession {
        val id = UUID.randomUUID()
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))
        suspendTransaction(db = database) {
            AdminSessionsTable.insert {
                it[AdminSessionsTable.id] = id
                it[adminAccountId] = adminId
                it[sessionTokenHash] = AdminSessionToken.hashOf(token)
                it[createdAt] = expiresAt.minusSeconds(8 * 3600).utc()
                it[AdminSessionsTable.lastSeenAt] = lastSeenAt.utc()
                it[AdminSessionsTable.idleExpiresAt] = idleExpiresAt.utc()
                it[AdminSessionsTable.expiresAt] = expiresAt.utc()
                it[AdminSessionsTable.revokedAt] = revokedAt?.utc()
            }
        }
        return CreatedSession(id, token)
    }

    /** 계정의 세션 행. 토큰 해시와 함께 돌려준다. */
    suspend fun sessionsOf(adminId: UUID): List<Pair<ByteArray, StoredSession>> =
        suspendTransaction(db = database) {
            AdminSessionsTable
                .selectAll()
                .where { AdminSessionsTable.adminAccountId eq adminId }
                .toList()
                .map { row ->
                    row[AdminSessionsTable.sessionTokenHash] to
                        StoredSession(
                            lastSeenAt = row[AdminSessionsTable.lastSeenAt].toInstant(),
                            idleExpiresAt = row[AdminSessionsTable.idleExpiresAt].toInstant(),
                            expiresAt = row[AdminSessionsTable.expiresAt].toInstant(),
                            revokedAt = row[AdminSessionsTable.revokedAt]?.toInstant(),
                        )
                }
        }

    /** 집계 키가 [scopeKey]인 로그인 실패 집계 행. */
    suspend fun throttleRows(scopeKey: ByteArray): List<ThrottleRow> =
        suspendTransaction(db = database) {
            LoginThrottlesTable
                .selectAll()
                .where { LoginThrottlesTable.scopeKey eq scopeKey }
                .toList()
                .map { ThrottleRow(it[LoginThrottlesTable.realm], it[LoginThrottlesTable.scopeType], it[LoginThrottlesTable.penaltyLevel]) }
        }

    suspend fun loadSession(id: UUID): StoredSession =
        suspendTransaction(db = database) {
            AdminSessionsTable.selectAll().where { AdminSessionsTable.id eq id }.single().let { row ->
                StoredSession(
                    lastSeenAt = row[AdminSessionsTable.lastSeenAt].toInstant(),
                    idleExpiresAt = row[AdminSessionsTable.idleExpiresAt].toInstant(),
                    expiresAt = row[AdminSessionsTable.expiresAt].toInstant(),
                    revokedAt = row[AdminSessionsTable.revokedAt]?.toInstant(),
                )
            }
        }

    data class CreatedAdmin(
        val id: UUID,
        val email: String,
    )

    data class StoredAssignment(
        val id: UUID,
        val roleCode: String,
        val grantedBy: UUID?,
        val grantedAt: Instant,
        val revokedBy: UUID?,
        val revokedAt: Instant?,
    )

    data class StoredAuditEvent(
        val type: String,
        val payload: String,
        val occurredAt: Instant,
    )

    data class CreatedSession(
        val id: UUID,
        val token: String,
    )

    data class ThrottleRow(
        val realm: String,
        val scopeType: String,
        val penaltyLevel: Int,
    )

    data class StoredSession(
        val lastSeenAt: Instant,
        val idleExpiresAt: Instant,
        val expiresAt: Instant,
        val revokedAt: Instant?,
    )

    // 픽스처에만 필요한 열이라 운영 테이블 정의에 없는 것들이다.
    private object AdminDeliveryTable : Table("admin_accounts") {
        val id = javaUUID("id")
        val status = text("invitation_delivery_status").nullable()
        val updatedAt = timestampWithTimeZone("invitation_delivery_updated_at").nullable()
    }

    private object AdminTokensTable : Table("admin_account_tokens") {
        val id = javaUUID("id")
        val adminAccountId = javaUUID("admin_account_id")
        val purpose = text("purpose")
        val tokenHash = binary("token_hash")
        val issuedByAdminId = javaUUID("issued_by_admin_id").nullable()
        val issuedAt = timestampWithTimeZone("issued_at")
        val expiresAt = timestampWithTimeZone("expires_at").nullable()
        val activatedAt = timestampWithTimeZone("activated_at").nullable()
        val consumedAt = timestampWithTimeZone("consumed_at").nullable()
        val revokedAt = timestampWithTimeZone("revoked_at").nullable()
    }

    // admin_roles는 auth 어댑터가 쓰지 않아 운영 테이블 정의가 없다. 픽스처에 필요한 열만 둔다.
    private object AdminRolesTable : Table("admin_roles") {
        val code = text("code")
        val name = text("name")
        val createdAt = timestampWithTimeZone("created_at")

        override val primaryKey = PrimaryKey(code)
    }

    private companion object {
        val random = SecureRandom()

        // 운영과 같은 매개변수로 해시해야 로그인 검증이 같은 경로를 탄다.
        val passwords = Argon2PasswordHashAdapter()

        fun Instant.utc(): OffsetDateTime = atOffset(ZoneOffset.UTC)
    }
}
