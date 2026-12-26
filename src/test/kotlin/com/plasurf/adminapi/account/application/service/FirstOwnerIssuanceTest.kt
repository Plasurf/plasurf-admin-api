package com.plasurf.adminapi.account.application.service

import com.plasurf.adminapi.account.adapter.inbound.cli.FirstOwnerCli
import com.plasurf.adminapi.account.application.port.inbound.FirstOwnerOutcome
import com.plasurf.adminapi.account.application.port.inbound.IssueFirstOwnerCommand
import com.plasurf.adminapi.account.application.port.inbound.IssueFirstOwnerUseCase
import com.plasurf.adminapi.account.application.port.outbound.LoadFirstOwnerStatePort
import com.plasurf.adminapi.audit.application.port.inbound.RecordAuditEventCommand
import com.plasurf.adminapi.audit.application.port.inbound.RecordAuditEventUseCase
import com.plasurf.adminapi.audit.application.service.AuditEventService
import com.plasurf.adminapi.shared.mail.MailDeliveryStatus
import com.plasurf.adminapi.shared.persistence.TransactionPort
import com.plasurf.adminapi.shared.token.OneTimeToken
import com.plasurf.adminapi.support.AdminFixtures
import com.plasurf.adminapi.support.InvitationFixtures
import com.plasurf.adminapi.support.PostgresTestDatabase
import com.plasurf.adminapi.support.RecordingMailSender
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.jetbrains.exposed.v1.r2dbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.r2dbc.transactions.suspendTransaction
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.http.MediaType
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.reactive.server.WebTestClient
import tools.jackson.databind.json.JsonMapper
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

// plasurf-docs infrastructure/initial-setup.md, design/data-model.md `admin_role_assignments`, `admin_account_tokens`, `audit_outbox`
// 활성 OWNER는 DB 전체에 하나뿐이라 따로 만든 데이터베이스를 쓰고, 테스트마다 비운다.
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["plasurf.first-owner.email= First-Owner@Example.com "],
)
@Import(RecordingMailSender.Config::class, FirstOwnerIssuanceTest.FailingAuditConfig::class)
@ExtendWith(OutputCaptureExtension::class)
class FirstOwnerIssuanceTest {
    @LocalServerPort
    private var port: Int = 0

    @Autowired
    private lateinit var issueFirstOwner: IssueFirstOwnerUseCase

    @Autowired
    private lateinit var cli: FirstOwnerCli

    @Autowired
    private lateinit var states: LoadFirstOwnerStatePort

    @Autowired
    private lateinit var transactions: TransactionPort

    @Autowired
    private lateinit var mail: RecordingMailSender

    @Autowired
    private lateinit var jsonMapper: JsonMapper

    private val admins = AdminFixtures(database.owner)
    private val invitations = InvitationFixtures(database.owner)

    /** 메일 발송기를 테스트끼리 함께 쓰므로 받는 주소를 나눈다. */
    private val email = "owner-${UUID.randomUUID()}@example.com"

    @BeforeEach
    fun clear() {
        runBlocking {
            suspendTransaction(db = database.owner) { TransactionManager.current().exec("TRUNCATE admin_accounts, audit_outbox CASCADE") }
        }
    }

    private fun issue(
        to: String = email,
        reissue: Boolean = false,
    ) = runBlocking { issueFirstOwner.issue(IssueFirstOwnerCommand(to, reissue)) }

    private fun account(of: String = email) = runBlocking { invitations.accountByEmail(of) }!!

    private fun links() = runBlocking { invitations.invitationTokensOf(account().id) }

    @Test
    @DisplayName("INVITED 계정에 OWNER만 부여하고 24시간 링크를 보내며, 부여자·발급자는 비우고 SYSTEM 감사 이벤트를 남긴다")
    fun issuesFirstOwner() {
        val result = issue()

        val account = account()
        assertThat(result.outcome).isEqualTo(FirstOwnerOutcome.INVITATION_SENT)
        assertThat(result.adminId).isEqualTo(account.id)
        assertThat(account.status).isEqualTo("INVITED")
        assertThat(account.deliveryStatus).isEqualTo("ACCEPTED")
        val role = runBlocking { admins.roleAssignmentsOf(account.id) }.single()
        assertThat(role.roleCode).isEqualTo("OWNER")
        assertThat(role.grantedBy).isNull()
        val link = links().single()
        assertThat(link.issuedBy).isNull()
        assertThat(link.tokenHash).isEqualTo(OneTimeToken.hashOf(mail.tokenSentTo(email)))
        assertThat(link.expiresAt).isEqualTo(link.activatedAt!!.plus(Duration.ofHours(24)))
        val event = runBlocking { admins.auditEventsFor(account.id) }.single()
        val payload = jsonMapper.readTree(event.payload)
        assertThat(event.type).isEqualTo("ADMIN_INVITED")
        assertThat(payload["source"].asString()).isEqualTo("admin-api")
        assertThat(payload["actor"]["type"].asString()).isEqualTo("SYSTEM")
        assertThat(payload["actor"]["id"].isNull).isTrue()
        assertThat(payload["requestId"].isNull).isTrue()
        assertThat(payload["details"]["roleCodes"].toList().map { it.asString() }).containsExactly("OWNER")
    }

    @Test
    @DisplayName("받은 링크로 비밀번호를 설정하면 활성화되고, 다시 실행해도 메일을 보내지 않는다")
    fun ownerAcceptsInvitation() {
        issue()

        accept(mail.tokenSentTo(email))

        assertThat(account().status).isEqualTo("ACTIVE")
        assertThat(issue(reissue = true).outcome).isEqualTo(FirstOwnerOutcome.ALREADY_ACTIVE)
        assertThat(mail.sentTo(email)).hasSize(1)
    }

    @Test
    @DisplayName("링크가 유효하면 다시 보내지 않고, 재발급을 명시하면 새 링크만 남기며 감사 이벤트는 늘지 않는다")
    fun reissuesOnlyWhenExplicit() {
        issue()

        assertThat(issue().outcome).isEqualTo(FirstOwnerOutcome.LINK_STILL_VALID)
        assertThat(mail.sentTo(email)).hasSize(1)

        assertThat(issue(reissue = true).outcome).isEqualTo(FirstOwnerOutcome.INVITATION_SENT)
        val (first, second) = links()
        assertThat(first.revokedAt).isNotNull()
        assertThat(second.activatedAt).isNotNull()
        assertThat(second.revokedAt).isNull()
        assertThat(second.issuedBy).isNull()
        assertThat(runBlocking { admins.auditEventsFor(account().id) }).hasSize(1)
    }

    @Test
    @DisplayName("링크는 만료 시각 직전까지만 유효하고, 만료되면 재발급을 명시하지 않아도 새 링크를 보낸다")
    fun reissuesExpiredLink() {
        issue()
        val link = links().single()
        val expiresAt = link.expiresAt!!

        fun usableAt(now: Instant) = runBlocking { transactions.inTransaction { states.hasUsableInvitation(account().id, now) } }
        assertThat(usableAt(expiresAt.minus(1, ChronoUnit.MICROS))).isTrue()
        assertThat(usableAt(expiresAt)).isFalse()

        runBlocking { invitations.setExpiresAt(link.id, link.activatedAt!!.plus(1, ChronoUnit.MICROS)) }
        assertThat(issue().outcome).isEqualTo(FirstOwnerOutcome.INVITATION_SENT)
        assertThat(links()).hasSize(2)
    }

    @Test
    @DisplayName("재발급 메일을 보내는 동안 이전 링크로 가입하면 새 링크를 활성화하지 않고 이미 활성화한 OWNER로 알린다")
    fun acceptedDuringReissue() {
        issue()
        val previous = mail.tokenSentTo(email)
        mail.duringNextSend(email) { accept(previous) }

        assertThat(issue(reissue = true).outcome).isEqualTo(FirstOwnerOutcome.ALREADY_ACTIVE)

        assertThat(account().status).isEqualTo("ACTIVE")
        assertThat(links().last().activatedAt).isNull()
    }

    // REVIEW.md R-05: 권한 부여와 감사 기록은 함께 커밋한다.
    @Test
    @DisplayName("감사 기록이 실패하면 계정·역할·링크가 모두 롤백되고 메일을 보내지 않는다")
    fun auditFailureRollsBack() {
        failAudit.set(true)
        try {
            assertThatThrownBy { issue() }.hasStackTraceContaining(AUDIT_FAILURE)
        } finally {
            failAudit.set(false)
        }

        assertThat(runBlocking { invitations.accountByEmail(email) }).isNull()
        assertThat(mail.sentTo(email)).isEmpty()
        // 남은 OWNER나 감사 이벤트가 있으면 다시 발급할 때 중단되거나 이벤트가 둘이 된다.
        assertThat(issue().outcome).isEqualTo(FirstOwnerOutcome.INVITATION_SENT)
        assertThat(runBlocking { admins.auditEventsFor(account().id) }).hasSize(1)
    }

    @Test
    @DisplayName("재발급 메일이 실패하면 유효하던 이전 링크를 그대로 쓸 수 있다")
    fun failedReissueKeepsPreviousLink() {
        issue()
        mail.nextResult(email, MailDeliveryStatus.FAILED)

        assertThat(issue(reissue = true).outcome).isEqualTo(FirstOwnerOutcome.DELIVERY_FAILED)

        accept(mail.sentTo(email).first().let { Regex("#token=([A-Za-z0-9_-]+)").find(it.text)!!.groupValues[1] })
        assertThat(account().status).isEqualTo("ACTIVE")
    }

    @Test
    @DisplayName("발송 실패나 접수 미확인 뒤 다시 실행하면 같은 계정에 새 링크를 보낸다")
    fun retriesAfterFailedDelivery() {
        mail.nextResult(email, MailDeliveryStatus.FAILED)
        mail.nextResult(email, MailDeliveryStatus.UNKNOWN)

        val failed = issue()
        val unknown = issue()
        val sent = issue()

        assertThat(listOf(failed, unknown, sent).map { it.outcome })
            .containsExactly(FirstOwnerOutcome.DELIVERY_FAILED, FirstOwnerOutcome.DELIVERY_UNKNOWN, FirstOwnerOutcome.INVITATION_SENT)
        assertThat(setOf(failed.adminId, unknown.adminId, sent.adminId)).containsExactly(account().id)
        assertThat(links().filter { it.activatedAt != null }).hasSize(1)
    }

    @Test
    @DisplayName("동시에 두 번 실행해도 계정과 OWNER는 하나이고 메일은 한 통이다")
    fun concurrentRunsCreateOneOwner() {
        val outcomes =
            runBlocking(Dispatchers.IO) {
                List(2) { async { issueFirstOwner.issue(IssueFirstOwnerCommand(email, reissue = false)).outcome } }.awaitAll()
            }

        assertThat(outcomes).contains(FirstOwnerOutcome.INVITATION_SENT)
        assertThat(outcomes - FirstOwnerOutcome.INVITATION_SENT)
            .isSubsetOf(FirstOwnerOutcome.DELIVERY_IN_PROGRESS, FirstOwnerOutcome.LINK_STILL_VALID)
        assertThat(mail.sentTo(email)).hasSize(1)
        assertThat(links()).hasSize(1)
    }

    @Test
    @DisplayName("다른 이메일에 OWNER가 있거나 승인된 이메일이 OWNER가 아닌 계정이면 아무것도 쓰거나 보내지 않고 중단한다")
    fun stopsWithoutChanges() {
        val superadmin = runBlocking { admins.createAdmin() }
        assertThat(issue(superadmin.email).outcome).isEqualTo(FirstOwnerOutcome.EMAIL_IN_USE)
        assertThat(mail.sentTo(superadmin.email)).isEmpty()

        issue()
        val other = "other-${UUID.randomUUID()}@example.com"
        assertThat(issue(other).outcome).isEqualTo(FirstOwnerOutcome.OWNER_IS_ANOTHER_ACCOUNT)
        assertThat(runBlocking { invitations.accountByEmail(other) }).isNull()
        assertThat(mail.sentTo(other)).isEmpty()
    }

    @Test
    @DisplayName("명령은 설정의 이메일을 정규화해 발급하고, 보낸 경우와 할 일이 없는 경우 0, 실패하면 1로 끝나며 이메일을 로그에 남기지 않는다")
    fun commandReportsExitCode(output: CapturedOutput) {
        val approved = "first-owner@example.com"
        mail.nextResult(approved, MailDeliveryStatus.FAILED)

        val exitCodes = runBlocking { listOf(cli.run(reissue = false), cli.run(reissue = false), cli.run(reissue = false)) }

        assertThat(exitCodes).containsExactly(1, 0, 0)
        assertThat(output.all).contains("DELIVERY_FAILED", "INVITATION_SENT", "LINK_STILL_VALID", account(approved).id.toString())
        assertThat(output.all.lowercase()).doesNotContain(approved)
    }

    private fun accept(token: String) {
        WebTestClient
            .bindToServer()
            .baseUrl("http://localhost:$port")
            .build()
            .post()
            .uri("/api/v1/auth/invitation-acceptances")
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue(jsonMapper.writeValueAsString(mapOf("token" to token, "password" to "owner-첫-비밀번호-2026")))
            .exchange()
            .expectStatus()
            .isNoContent
    }

    @TestConfiguration
    class FailingAuditConfig {
        /** [failAudit]을 켜면 실제로 기록한 뒤 실패한다. */
        @Bean
        @Primary
        fun failingAudit(real: AuditEventService): RecordAuditEventUseCase =
            object : RecordAuditEventUseCase {
                override suspend fun record(command: RecordAuditEventCommand): UUID =
                    real.record(command).also { check(!failAudit.get()) { AUDIT_FAILURE } }
            }
    }

    companion object {
        private const val AUDIT_FAILURE = "테스트가 일부러 실패시킨 감사 기록"
        private val failAudit = AtomicBoolean(false)
        private val database = PostgresTestDatabase.isolated("first_owner")

        @JvmStatic
        @DynamicPropertySource
        fun database(registry: DynamicPropertyRegistry) = database.appProperties.forEach { (name, value) -> registry.add(name) { value } }
    }
}
