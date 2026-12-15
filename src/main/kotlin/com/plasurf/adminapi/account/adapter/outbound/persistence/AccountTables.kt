package com.plasurf.adminapi.account.adapter.outbound.persistence

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

// plasurf-infra migrations V5(테이블), V7(외래 키), V8(제약)과 같은 정의. 이 저장소는 스키마를 바꾸지 않는다 (ADR 0006).
// auth도 같은 테이블을 읽지만 목적이 달라 정의를 나누지 않고 각자 둔다. 쓰는 열만 정의한다.

internal object AccountAdminsTable : Table("admin_accounts") {
    val id = javaUUID("id")
    val email = text("email")
    val passwordHash = text("password_hash")
    val status = text("status")
    val createdAt = timestampWithTimeZone("created_at")
    val updatedAt = timestampWithTimeZone("updated_at")
    val activatedAt = timestampWithTimeZone("activated_at").nullable()
    val lastInvitationTokenId = javaUUID("last_invitation_token_id").nullable()
    val invitationDeliveryStatus = text("invitation_delivery_status").nullable()
    val invitationDeliveryUpdatedAt = timestampWithTimeZone("invitation_delivery_updated_at").nullable()

    override val primaryKey = PrimaryKey(id)
}

internal object AccountRoleAssignmentsTable : Table("admin_role_assignments") {
    val id = javaUUID("id")
    val adminAccountId = javaUUID("admin_account_id")
    val roleCode = text("role_code")
    val grantedByAdminId = javaUUID("granted_by_admin_id").nullable()
    val grantedAt = timestampWithTimeZone("granted_at")
    val revokedByAdminId = javaUUID("revoked_by_admin_id").nullable()
    val revokedAt = timestampWithTimeZone("revoked_at").nullable()

    override val primaryKey = PrimaryKey(id)
}

internal object AccountTokensTable : Table("admin_account_tokens") {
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
