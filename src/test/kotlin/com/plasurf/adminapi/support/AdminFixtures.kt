package com.plasurf.adminapi.support

import com.plasurf.adminapi.auth.adapter.outbound.crypto.Argon2PasswordHashAdapter
import com.plasurf.adminapi.auth.adapter.outbound.persistence.AdminAccountsTable
import com.plasurf.adminapi.auth.adapter.outbound.persistence.AdminRoleAssignmentsTable
import com.plasurf.adminapi.auth.adapter.outbound.persistence.AdminSessionsTable
import com.plasurf.adminapi.auth.adapter.outbound.persistence.LoginThrottlesTable
import com.plasurf.adminapi.auth.domain.AdminAccountStatus
import com.plasurf.adminapi.auth.domain.AdminRole
import com.plasurf.adminapi.auth.domain.AdminSessionToken
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.jetbrains.exposed.v1.r2dbc.insert
import org.jetbrains.exposed.v1.r2dbc.insertIgnore
import org.jetbrains.exposed.v1.r2dbc.selectAll
import org.jetbrains.exposed.v1.r2dbc.transactions.suspendTransaction
import java.security.SecureRandom
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Base64
import java.util.UUID

/**
 * DB 테스트용 관리자 계정·역할·세션. 운영의 최초 OWNER 발급 절차가 없어 테스트가 직접 넣는다 (docs/conventions.md "테스트").
 *
 * 테스트끼리 DB를 함께 쓰므로 계정마다 고유 ID·이메일을 만든다. 활성 OWNER는 전체에서 하나만 허용되므로
 * (`uq_admin_owner_active`) OWNER는 해제된 이력으로만 넣는다.
 */
class AdminFixtures(
    private val database: R2dbcDatabase,
) {
    suspend fun createAdmin(
        status: AdminAccountStatus = AdminAccountStatus.ACTIVE,
        activeRoles: Set<AdminRole> = setOf(AdminRole.SUPERADMIN),
        revokedRoles: Set<AdminRole> = emptySet(),
        password: String? = null,
        emailLocalPart: String = "admin",
    ): CreatedAdmin {
        require(AdminRole.OWNER !in activeRoles) { "활성 OWNER는 DB 전체에서 하나뿐이라 테스트끼리 충돌한다" }
        val id = UUID.randomUUID()
        val email = "$emailLocalPart-$id@example.com"
        val at = Instant.now().minusSeconds(3600).utc()
        val passwordHash = password?.let { passwords.hash(it) } ?: "fixture-not-a-hash"
        suspendTransaction(db = database) {
            AdminRole.entries.forEach { role ->
                AdminRolesTable.insertIgnore {
                    it[code] = role.name
                    it[name] = role.name
                    it[createdAt] = at
                }
            }
            AdminAccountsTable.insert {
                it[AdminAccountsTable.id] = id
                it[AdminAccountsTable.email] = email
                it[AdminAccountsTable.passwordHash] = passwordHash
                it[AdminAccountsTable.status] = status.name
                it[createdAt] = at
                it[updatedAt] = at
                it[activatedAt] = at.takeIf { status == AdminAccountStatus.ACTIVE }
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
