package com.plasurf.adminapi.auth.adapter.outbound.persistence

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

// plasurf-infra migrations V5(테이블), V7(외래 키), V8(제약), V9(재설정 요청 집계)와 같은 정의. 이 저장소는 스키마를 바꾸지 않는다 (ADR 0006).
// 쓰는 열만 정의한다. 다른 열은 기본값이 없어도 이 어댑터가 넣지 않는 행에만 있다.

internal object AdminAccountsTable : Table("admin_accounts") {
    val id = javaUUID("id")
    val email = text("email")
    val passwordHash = text("password_hash")
    val status = text("status")
    val createdAt = timestampWithTimeZone("created_at")
    val updatedAt = timestampWithTimeZone("updated_at")
    val activatedAt = timestampWithTimeZone("activated_at").nullable()

    override val primaryKey = PrimaryKey(id)
}

internal object AdminRoleAssignmentsTable : Table("admin_role_assignments") {
    val id = javaUUID("id")
    val adminAccountId = javaUUID("admin_account_id")
    val roleCode = text("role_code")
    val grantedByAdminId = javaUUID("granted_by_admin_id").nullable()
    val grantedAt = timestampWithTimeZone("granted_at")
    val revokedByAdminId = javaUUID("revoked_by_admin_id").nullable()
    val revokedAt = timestampWithTimeZone("revoked_at").nullable()

    override val primaryKey = PrimaryKey(id)
}

internal object AdminSessionsTable : Table("admin_sessions") {
    val id = javaUUID("id")
    val adminAccountId = javaUUID("admin_account_id")
    val sessionTokenHash = binary("session_token_hash")
    val createdAt = timestampWithTimeZone("created_at")
    val lastSeenAt = timestampWithTimeZone("last_seen_at")
    val idleExpiresAt = timestampWithTimeZone("idle_expires_at")
    val expiresAt = timestampWithTimeZone("expires_at")
    val revokedAt = timestampWithTimeZone("revoked_at").nullable()

    override val primaryKey = PrimaryKey(id)
}

internal object LoginThrottlesTable : Table("login_throttles") {
    val realm = text("realm")
    val scopeType = text("scope_type")
    val scopeKey = binary("scope_key")
    val windowStartedAt = timestampWithTimeZone("window_started_at")
    val failureCount = integer("failure_count")
    val penaltyLevel = integer("penalty_level")
    val blockedUntil = timestampWithTimeZone("blocked_until").nullable()
    val lastFailedAt = timestampWithTimeZone("last_failed_at")
    val expiresAt = timestampWithTimeZone("expires_at")

    override val primaryKey = PrimaryKey(realm, scopeType, scopeKey)
}

internal object AdminAccountTokensTable : Table("admin_account_tokens") {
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

    override val primaryKey = PrimaryKey(id)
}

internal object PasswordResetRequestsTable : Table("password_reset_requests") {
    val id = javaUUID("id")
    val realm = text("realm")
    val scopeType = text("scope_type")
    val scopeKey = binary("scope_key")
    val requestedAt = timestampWithTimeZone("requested_at")
    val expiresAt = timestampWithTimeZone("expires_at")

    override val primaryKey = PrimaryKey(id)
}
