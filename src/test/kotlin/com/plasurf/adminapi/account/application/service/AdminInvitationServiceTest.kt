package com.plasurf.adminapi.account.application.service

import com.plasurf.adminapi.account.application.port.inbound.GetAdminAccountUseCase
import com.plasurf.adminapi.account.application.port.inbound.InviteAdminCommand
import com.plasurf.adminapi.account.application.port.inbound.ReissueAdminInvitationCommand
import com.plasurf.adminapi.account.application.port.outbound.AdminInvitationsPort
import com.plasurf.adminapi.account.application.port.outbound.ChangeAdminRolesPort
import com.plasurf.adminapi.account.application.port.outbound.InvitationMailPort
import com.plasurf.adminapi.account.application.port.outbound.InvitationTarget
import com.plasurf.adminapi.account.domain.AdminAccountStatus
import com.plasurf.adminapi.account.domain.InvitationAttempt
import com.plasurf.adminapi.account.domain.InvitationDeliveryStatus
import com.plasurf.adminapi.audit.application.port.inbound.RecordAuditEventCommand
import com.plasurf.adminapi.audit.application.port.inbound.RecordAuditEventUseCase
import com.plasurf.adminapi.auth.application.port.inbound.HashPasswordUseCase
import com.plasurf.adminapi.shared.auth.AdminPermissionDeniedException
import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.shared.auth.AuthenticatedAdmin
import com.plasurf.adminapi.shared.mail.MailDeliveryStatus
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

// 세션 확인 뒤 행위자 역할이 바뀐 경우처럼 실제 DB로 재현하기 어려운 순서를 가짜 포트로 확인한다.
class AdminInvitationServiceTest {
    private val actorId = UUID.randomUUID()
    private val targetId = UUID.randomUUID()
    private val writes = mutableListOf<String>()

    /** 잠근 뒤 다시 읽은 행위자 역할이 [actorRoles]인 저장소. */
    private fun rolesPort(actorRoles: Set<AdminRole>) =
        object : ChangeAdminRolesPort {
            override suspend fun lockAccounts(adminIds: Set<UUID>) = adminIds

            override suspend fun activeAssignmentsOf(adminIds: Set<UUID>) =
                mapOf(actorId to actorRoles.associateWith { UUID.randomUUID() }).filterKeys { it in adminIds }

            override suspend fun grant(
                adminId: UUID,
                role: AdminRole,
                grantedBy: UUID,
                at: Instant,
            ) = UUID.randomUUID().also { writes += "grant" }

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
            ) = 0
        }

    private val invitationsPort =
        object : AdminInvitationsPort {
            override suspend fun createInvitedAccount(
                adminId: UUID,
                email: String,
                passwordHash: String,
                at: Instant,
            ) = true.also { writes += "account" }

            override suspend fun targetOf(adminId: UUID) =
                InvitationTarget("target@example.com", AdminAccountStatus.INVITED).takeIf { adminId == targetId }

            override suspend fun startAttempt(
                adminId: UUID,
                attemptId: UUID,
                tokenHash: ByteArray,
                issuedBy: UUID,
                at: Instant,
            ) {
                writes += "attempt"
            }

            override suspend fun attemptOf(adminId: UUID): InvitationAttempt? = null

            override suspend fun activate(
                adminId: UUID,
                attemptId: UUID,
                at: Instant,
                expiresAt: Instant,
            ) {
                writes += "activate"
            }

            override suspend fun recordDelivery(
                adminId: UUID,
                status: InvitationDeliveryStatus,
                at: Instant,
            ) {
                writes += "delivery"
            }
        }

    private val mailSent = mutableListOf<String>()

    private fun service(actorRoles: Set<AdminRole>) =
        AdminInvitationService(
            invitations = invitationsPort,
            roles = rolesPort(actorRoles),
            mail =
                object : InvitationMailPort {
                    override suspend fun send(
                        email: String,
                        token: String,
                    ) = MailDeliveryStatus.ACCEPTED.also { mailSent += email }
                },
            passwords =
                object : HashPasswordUseCase {
                    override suspend fun hash(password: String) = "hash"
                },
            audit =
                object : RecordAuditEventUseCase {
                    override suspend fun record(command: RecordAuditEventCommand) = UUID.randomUUID().also { writes += "audit" }
                },
            accounts =
                object : GetAdminAccountUseCase {
                    override suspend fun get(query: com.plasurf.adminapi.account.application.port.inbound.GetAdminAccountQuery) =
                        error("호출되면 안 된다")
                },
            transactions =
                object : TransactionPort {
                    override suspend fun <T> inTransaction(block: suspend () -> T): T = block()
                },
            clock = Clock.fixed(Instant.parse("2026-12-15T00:00:00Z"), ZoneOffset.UTC),
        )

    /** 세션 확인 때는 SUPERADMIN이었던 행위자. */
    private val actor = AuthenticatedAdmin(UUID.randomUUID(), actorId, "actor@example.com", setOf(AdminRole.SUPERADMIN), Instant.MAX)

    @Test
    @DisplayName("잠근 뒤 다시 읽은 행위자 역할에 관리자 관리 권한이 없으면 초대·재발급 모두 403이고 아무것도 쓰거나 보내지 않는다")
    fun rechecksActorRolesAfterLock() {
        val service = service(actorRoles = emptySet())

        assertThatThrownBy { runBlocking { service.invite(InviteAdminCommand(actor, "new@example.com", setOf(AdminRole.SUPERADMIN))) } }
            .isInstanceOf(AdminPermissionDeniedException::class.java)
        assertThatThrownBy { runBlocking { service.reissue(ReissueAdminInvitationCommand(actor, targetId)) } }
            .isInstanceOf(AdminPermissionDeniedException::class.java)

        assertThat(writes).isEmpty()
        assertThat(mailSent).isEmpty()
    }

    // 범위 규칙도 행위자 역할을 보지만 대상 확인 뒤에 돈다. 다시 읽은 역할로 먼저 막아야 없는 대상이 404로 드러나지 않는다.
    @Test
    @DisplayName("잠근 뒤 다시 읽은 행위자 역할에 권한이 없으면 재발급 대상이 없어도 404가 아니라 403이다")
    fun recheckComesBeforeExistence() {
        assertThatThrownBy {
            runBlocking {
                service(
                    actorRoles = emptySet(),
                ).reissue(ReissueAdminInvitationCommand(actor, UUID.randomUUID()))
            }
        }.isInstanceOf(AdminPermissionDeniedException::class.java)
    }
}
