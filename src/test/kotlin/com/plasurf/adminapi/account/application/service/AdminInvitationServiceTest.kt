package com.plasurf.adminapi.account.application.service

import com.plasurf.adminapi.account.application.port.inbound.FirstOwnerOutcome
import com.plasurf.adminapi.account.application.port.inbound.GetAdminAccountUseCase
import com.plasurf.adminapi.account.application.port.inbound.InviteAdminCommand
import com.plasurf.adminapi.account.application.port.inbound.IssueFirstOwnerCommand
import com.plasurf.adminapi.account.application.port.inbound.ReissueAdminInvitationCommand
import com.plasurf.adminapi.account.application.port.outbound.AdminInvitationsPort
import com.plasurf.adminapi.account.application.port.outbound.ChangeAdminRolesPort
import com.plasurf.adminapi.account.application.port.outbound.InvitationMailPort
import com.plasurf.adminapi.account.application.port.outbound.InvitationTarget
import com.plasurf.adminapi.account.application.port.outbound.LoadFirstOwnerStatePort
import com.plasurf.adminapi.account.domain.AdminAccountStatus
import com.plasurf.adminapi.account.domain.InvitationAttempt
import com.plasurf.adminapi.account.domain.InvitationDelivery
import com.plasurf.adminapi.account.domain.InvitationDeliveryStatus
import com.plasurf.adminapi.audit.application.port.inbound.RecordAuditEventCommand
import com.plasurf.adminapi.audit.application.port.inbound.RecordAuditEventUseCase
import com.plasurf.adminapi.auth.application.port.inbound.HashPasswordUseCase
import com.plasurf.adminapi.shared.auth.AdminPermissionDeniedException
import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.shared.auth.AuthenticatedAdmin
import com.plasurf.adminapi.shared.mail.MailDeliveryStatus
import com.plasurf.adminapi.shared.persistence.TransactionPort
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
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
            // 시도를 저장한 뒤의 잠금은 결과 반영 단계의 잠금이다.
            override suspend fun lockAccounts(adminIds: Set<UUID>) = adminIds.also { if (lastAttempt != null) now = now.plus(lockWait) }

            override suspend fun activeAssignmentsOf(adminIds: Set<UUID>) =
                mapOf(actorId to actorRoles.associateWith { UUID.randomUUID() }).filterKeys { it in adminIds }

            override suspend fun grant(
                adminId: UUID,
                role: AdminRole,
                grantedBy: UUID?,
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

    private var lastAttempt: Pair<UUID, Instant>? = null

    private val invitationsPort =
        object : AdminInvitationsPort {
            override suspend fun createInvitedAccount(
                adminId: UUID,
                email: String,
                passwordHash: String,
                at: Instant,
            ) = true.also {
                writes += "account"
                now = now.plus(createTakes)
            }

            override suspend fun targetOf(adminId: UUID) =
                InvitationTarget("target@example.com", AdminAccountStatus.INVITED).takeIf { adminId == targetId }

            override suspend fun startAttempt(
                adminId: UUID,
                attemptId: UUID,
                tokenHash: ByteArray,
                issuedBy: UUID?,
                at: Instant,
            ) {
                writes += "attempt"
                lastAttempt = attemptId to at
            }

            override suspend fun attemptOf(adminId: UUID): InvitationAttempt? =
                lastAttempt?.let { (id, at) ->
                    InvitationAttempt(AdminAccountStatus.INVITED, id, at, false, InvitationDelivery(InvitationDeliveryStatus.PENDING, at))
                }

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
                recorded += status
            }
        }

    private val mailSent = mutableListOf<String>()

    /** 서비스가 보는 현재 시각. 발송과 결과 반영 잠금이 걸린 시간만큼 흐른다. */
    private var now = Instant.parse("2026-12-15T00:00:00Z")
    private var mailTakes = Duration.ZERO
    private var lockWait = Duration.ZERO
    private var commitTakes = Duration.ZERO
    private var createTakes = Duration.ZERO

    private val clock =
        object : Clock() {
            override fun instant() = now

            override fun getZone() = ZoneOffset.UTC

            override fun withZone(zone: ZoneId) = this
        }

    /** 메일 발송이 시작되면 완료되고, [releaseMail]이 완료될 때까지 발송을 붙잡는다. */
    private val mailStarted = CompletableDeferred<Unit>()
    private var releaseMail: CompletableDeferred<Unit>? = null
    private var mailFailure: RuntimeException? = null
    private val recorded = mutableListOf<InvitationDeliveryStatus>()

    private val mailPort =
        object : InvitationMailPort {
            override suspend fun send(
                email: String,
                token: String,
            ): MailDeliveryStatus {
                mailSent += email
                mailStarted.complete(Unit)
                releaseMail?.await()
                mailFailure?.let { throw it }
                now = now.plus(mailTakes)
                return MailDeliveryStatus.ACCEPTED
            }
        }

    private val transactions =
        object : TransactionPort {
            override suspend fun <T> inTransaction(block: suspend () -> T): T = block().also { now = now.plus(commitTakes) }
        }

    private fun service(actorRoles: Set<AdminRole>) =
        AdminInvitationService(
            invitations = invitationsPort,
            roles = rolesPort(actorRoles),
            sender = InvitationSender(invitationsPort, rolesPort(actorRoles), mailPort, transactions, clock),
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
            transactions = transactions,
            clock = clock,
        )

    /** 아직 OWNER도 계정도 없는 상태의 최초 OWNER 발급. */
    private fun firstOwnerService() =
        FirstOwnerIssuanceService(
            states =
                object : LoadFirstOwnerStatePort {
                    override suspend fun lockIssuance() = Unit

                    override suspend fun activeOwnerId(): UUID? = null

                    override suspend fun accountIdOf(email: String): UUID? = null

                    override suspend fun hasUsableInvitation(
                        adminId: UUID,
                        now: Instant,
                    ) = false
                },
            invitations = invitationsPort,
            roles = rolesPort(emptySet()),
            sender = InvitationSender(invitationsPort, rolesPort(emptySet()), mailPort, transactions, clock),
            passwords =
                object : HashPasswordUseCase {
                    override suspend fun hash(password: String) = "hash"
                },
            audit =
                object : RecordAuditEventUseCase {
                    override suspend fun record(command: RecordAuditEventCommand) = UUID.randomUUID().also { writes += "audit" }
                },
            transactions = transactions,
            clock = clock,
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

    // 관리자 웹이 연결을 끊으면 요청 코루틴이 취소된다. 메일은 이미 접수됐을 수 있으므로 결과 반영은 끝까지 해야 한다.
    @Test
    @DisplayName("메일을 보내는 동안 요청이 취소돼도 링크 활성화와 발송 결과 기록은 끝까지 한다")
    fun settlesEvenIfRequestIsCancelled() {
        releaseMail = CompletableDeferred()
        val service = service(actorRoles = setOf(AdminRole.SUPERADMIN))

        runBlocking {
            val request = launch { service.invite(InviteAdminCommand(actor, "new@example.com", setOf(AdminRole.SUPERADMIN))) }
            mailStarted.await()
            request.cancel()
            releaseMail!!.complete(Unit)
            request.join()
        }

        assertThat(writes).containsSubsequence("attempt", "activate", "delivery")
    }

    // 발송 포트는 예외를 던지지 않기로 했지만, 구현 버그가 있어도 결과를 남겨야 한다(PR #61 리뷰).
    @Test
    @DisplayName("발송 포트가 예외를 던져도 UNKNOWN으로 기록하고 링크는 활성화하지 않은 채 정상으로 돌려준다")
    fun recordsUnknownWhenMailPortThrows() {
        mailFailure = IllegalStateException("메일 구현 버그")
        val service = service(actorRoles = setOf(AdminRole.SUPERADMIN))

        val delivery = runBlocking { service.reissue(ReissueAdminInvitationCommand(actor, targetId)) }

        assertThat(delivery.status).isEqualTo(InvitationDeliveryStatus.UNKNOWN)
        assertThat(recorded).containsExactly(InvitationDeliveryStatus.UNKNOWN)
        assertThat(writes).contains("attempt", "delivery").doesNotContain("activate")
    }

    // plasurf-docs design/authentication.md "초대 메일 접수 확인": 시도 시작부터 5초 안에 받은 응답만 반영한다.
    @Test
    @DisplayName("접수 응답을 5초 뒤에 받으면 UNKNOWN이고 링크를 활성화하지 않는다")
    fun lateResponseIsUnknown() {
        mailTakes = Duration.ofSeconds(6)

        val delivery = runBlocking { service(setOf(AdminRole.SUPERADMIN)).reissue(ReissueAdminInvitationCommand(actor, targetId)) }

        assertThat(delivery.status).isEqualTo(InvitationDeliveryStatus.UNKNOWN)
        assertThat(writes).doesNotContain("activate")
    }

    // 같은 이메일의 동시 초대를 기다리는 등으로 계정 저장이 늦어도, 접수 시한은 그 뒤에 저장한 시도부터 센다(PR #96 리뷰).
    @Test
    @DisplayName("초대에서 계정 저장이 5초 넘게 걸려도 메일을 보내고 접수로 기록한다")
    fun slowAccountCreationDoesNotCountTowardDeadline() {
        createTakes = Duration.ofSeconds(6)
        val service = service(setOf(AdminRole.SUPERADMIN))

        // 응답용 계정 조회는 이 테스트의 가짜 포트가 막는다. 발송 결과는 그 전에 기록한다.
        runCatching { runBlocking { service.invite(InviteAdminCommand(actor, "new@example.com", setOf(AdminRole.SUPERADMIN))) } }

        assertThat(mailSent).containsExactly("new@example.com")
        assertThat(recorded).containsExactly(InvitationDeliveryStatus.ACCEPTED)
        assertThat(writes).contains("activate")
    }

    @Test
    @DisplayName("최초 OWNER 신규 발급에서 계정 저장이 5초 넘게 걸려도 메일을 보내고 접수로 기록한다")
    fun slowFirstOwnerCreationDoesNotCountTowardDeadline() {
        createTakes = Duration.ofSeconds(6)

        val result = runBlocking { firstOwnerService().issue(IssueFirstOwnerCommand("owner@example.com", reissue = false)) }

        assertThat(result.outcome).isEqualTo(FirstOwnerOutcome.INVITATION_SENT)
        assertThat(mailSent).containsExactly("owner@example.com")
        assertThat(recorded).containsExactly(InvitationDeliveryStatus.ACCEPTED)
    }

    @Test
    @DisplayName("커밋이 늦어 접수 시한이 지났으면 메일을 보내지 않고 FAILED로 기록하며 링크를 활성화하지 않는다")
    fun doesNotSendAfterDeadline() {
        commitTakes = Duration.ofSeconds(5)

        val delivery = runBlocking { service(setOf(AdminRole.SUPERADMIN)).reissue(ReissueAdminInvitationCommand(actor, targetId)) }

        assertThat(delivery.status).isEqualTo(InvitationDeliveryStatus.FAILED)
        assertThat(mailSent).isEmpty()
        assertThat(writes).doesNotContain("activate")
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    @DisplayName("커밋이 늦은 만큼 접수를 덜 기다리고, 남은 시간 안에 응답이 없으면 UNKNOWN이다")
    fun waitsOnlyForRemainingTime() =
        runTest {
            // 남은 시간은 0.3초다. 발송기는 끝내 답하지 않는다.
            commitTakes = Duration.ofMillis(4_700)
            releaseMail = CompletableDeferred()

            val delivery = async { service(setOf(AdminRole.SUPERADMIN)).reissue(ReissueAdminInvitationCommand(actor, targetId)) }

            advanceTimeBy(299)
            runCurrent()
            assertThat(mailSent).hasSize(1)
            assertThat(delivery.isCompleted).isFalse()

            advanceTimeBy(1)
            runCurrent()
            assertThat(delivery.isCompleted).isTrue()
            assertThat(delivery.await().status).isEqualTo(InvitationDeliveryStatus.UNKNOWN)
            assertThat(writes).doesNotContain("activate")
        }

    @Test
    @DisplayName("접수 응답을 5초 안에 받았으면 반영할 때 잠금을 오래 기다려도 접수로 기록하고 링크를 활성화한다")
    fun lockWaitDoesNotCountTowardDeadline() {
        mailTakes = Duration.ofSeconds(4)
        lockWait = Duration.ofSeconds(3)

        val delivery = runBlocking { service(setOf(AdminRole.SUPERADMIN)).reissue(ReissueAdminInvitationCommand(actor, targetId)) }

        assertThat(delivery.status).isEqualTo(InvitationDeliveryStatus.ACCEPTED)
        assertThat(writes).contains("activate")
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
