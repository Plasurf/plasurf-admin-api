package com.plasurf.adminapi.account.application.service

import com.plasurf.adminapi.account.application.port.inbound.ChangeAdminRoleCommand
import com.plasurf.adminapi.account.application.port.outbound.ChangeAdminRolesPort
import com.plasurf.adminapi.audit.application.port.inbound.RecordAuditEventCommand
import com.plasurf.adminapi.audit.application.port.inbound.RecordAuditEventUseCase
import com.plasurf.adminapi.shared.auth.AdminPermissionDeniedException
import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.shared.auth.AuthenticatedAdmin
import com.plasurf.adminapi.shared.persistence.TransactionPort
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

// 세션 확인 뒤 역할이 바뀐 경우처럼 실제 DB로 재현하기 어려운 순서를 가짜 포트로 확인한다.
class AdminRoleChangeServiceTest {
    private val actorId = UUID.randomUUID()
    private val targetId = UUID.randomUUID()

    private class FakePort(
        val existing: Set<UUID>,
        val assignments: Map<UUID, Map<AdminRole, UUID>>,
    ) : ChangeAdminRolesPort {
        val writes = mutableListOf<String>()

        override suspend fun lockAccounts(adminIds: Set<UUID>) = adminIds intersect existing

        override suspend fun activeAssignmentsOf(adminIds: Set<UUID>) = assignments.filterKeys { it in adminIds }

        override suspend fun grant(
            adminId: UUID,
            role: AdminRole,
            grantedBy: UUID?,
            at: Instant,
        ): UUID = UUID.randomUUID().also { writes += "grant" }

        override suspend fun revoke(
            assignmentId: UUID,
            revokedBy: UUID,
            at: Instant,
        ) {
            writes += "revoke"
        }

        override suspend fun revokeUnusedInvitationsIssuedBy(
            issuerId: UUID,
            at: Instant,
        ): Int = 0.also { writes += "revokeInvitations" }
    }

    private val audited = mutableListOf<RecordAuditEventCommand>()

    private fun service(port: FakePort) =
        AdminRoleChangeService(
            roles = port,
            audit =
                object : RecordAuditEventUseCase {
                    override suspend fun record(command: RecordAuditEventCommand): UUID = UUID.randomUUID().also { audited += command }
                },
            transactions =
                object : TransactionPort {
                    override suspend fun <T> inTransaction(block: suspend () -> T): T = block()
                },
            clock = Clock.fixed(Instant.parse("2026-12-15T00:00:00Z"), ZoneOffset.UTC),
        )

    /** 세션 확인 때는 SUPERADMIN이었던 행위자. */
    private fun command() =
        ChangeAdminRoleCommand(
            AuthenticatedAdmin(UUID.randomUUID(), actorId, "actor@example.com", setOf(AdminRole.SUPERADMIN), Instant.MAX),
            targetId,
            AdminRole.SUPERADMIN,
        )

    @Test
    @DisplayName("잠근 뒤 다시 읽은 행위자 역할에 관리자 관리 권한이 없으면 대상이 있어도 403이고 아무것도 쓰지 않는다")
    fun rechecksActorRolesAfterLock() {
        val port = FakePort(existing = setOf(actorId, targetId), assignments = emptyMap())

        assertThatThrownBy { runBlocking { service(port).grant(command()) } }.isInstanceOf(AdminPermissionDeniedException::class.java)
        assertThatThrownBy { runBlocking { service(port).revoke(command()) } }.isInstanceOf(AdminPermissionDeniedException::class.java)

        assertThat(port.writes).isEmpty()
        assertThat(audited).isEmpty()
    }

    @Test
    @DisplayName("잠근 뒤 다시 읽은 행위자 역할에 권한이 없으면 대상이 없어도 404가 아니라 403이다")
    fun recheckComesBeforeExistence() {
        val port = FakePort(existing = setOf(actorId), assignments = emptyMap())

        assertThatThrownBy { runBlocking { service(port).grant(command()) } }.isInstanceOf(AdminPermissionDeniedException::class.java)
    }

    @Test
    @DisplayName("잠근 뒤 대상이 OWNER가 됐으면 SUPERADMIN 행위자는 403이다")
    fun rechecksTargetRolesAfterLock() {
        val port =
            FakePort(
                existing = setOf(actorId, targetId),
                assignments =
                    mapOf(
                        actorId to mapOf(AdminRole.SUPERADMIN to UUID.randomUUID()),
                        targetId to mapOf(AdminRole.OWNER to UUID.randomUUID()),
                    ),
            )

        assertThatThrownBy { runBlocking { service(port).grant(command()) } }.isInstanceOf(AdminPermissionDeniedException::class.java)

        assertThat(port.writes).isEmpty()
    }
}
