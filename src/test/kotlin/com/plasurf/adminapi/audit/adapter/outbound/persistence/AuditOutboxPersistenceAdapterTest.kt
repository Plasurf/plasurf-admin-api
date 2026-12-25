package com.plasurf.adminapi.audit.adapter.outbound.persistence

import com.plasurf.adminapi.audit.application.port.inbound.AuditActor
import com.plasurf.adminapi.audit.application.port.inbound.AuditDetails
import com.plasurf.adminapi.audit.application.port.inbound.AuditEventType
import com.plasurf.adminapi.audit.application.port.inbound.AuditTarget
import com.plasurf.adminapi.audit.application.port.inbound.AuditTargetType
import com.plasurf.adminapi.audit.application.port.inbound.RecordAuditEventCommand
import com.plasurf.adminapi.audit.application.port.inbound.RecordAuditEventUseCase
import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.shared.persistence.TransactionPort
import com.plasurf.adminapi.support.AdminFixtures
import com.plasurf.adminapi.support.PostgresTestDatabase
import kotlinx.coroutines.flow.singleOrNull
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.TextColumnType
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.jetbrains.exposed.v1.r2dbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.r2dbc.transactions.suspendTransaction
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.http.ResponseEntity
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.reactive.server.WebTestClient
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit
import java.util.UUID

// 기록 유스케이스로 남긴 감사 이벤트가 audit_outbox에 업무 트랜잭션과 함께 저장되는지 실제 PostgreSQL로 확인한다.
// plasurf-docs design/data-model.md audit_outbox, "감사 이벤트 공통 형식", "감사 이벤트 종류와 기록 시점",
// design/data-lifecycle.md "감사 이벤트 전송"
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(AuditOutboxPersistenceAdapterTest.ProbeConfig::class)
class AuditOutboxPersistenceAdapterTest {
    @LocalServerPort
    private var port: Int = 0

    @Autowired
    private lateinit var audit: RecordAuditEventUseCase

    @Autowired
    private lateinit var transactions: TransactionPort

    @Autowired
    private lateinit var database: R2dbcDatabase

    @Autowired
    private lateinit var jsonMapper: JsonMapper

    private val occurredAt = Instant.parse("2026-12-15T05:00:00.123456Z")

    private fun roleRevoked() =
        RecordAuditEventCommand(
            occurredAt = occurredAt,
            actor = AuditActor.admin(UUID.randomUUID()),
            target = AuditTarget.adminAccount(UUID.randomUUID()),
            details = AuditDetails.AdminRoleRevoked(AdminRole.SUPERADMIN, UUID.randomUUID(), revokedInvitationCount = 2),
        )

    private fun stored(eventId: UUID): StoredEvent? =
        runBlocking {
            suspendTransaction(db = database) {
                TransactionManager
                    .current()
                    .exec(
                        "SELECT event_type, payload::text, occurred_at, next_attempt_at, attempt_count FROM audit_outbox " +
                            "WHERE event_id = CAST(? AS uuid)",
                        listOf(TextColumnType() to eventId.toString()),
                    ) { row ->
                        StoredEvent(
                            type = row.get(0, String::class.java)!!,
                            payload = jsonMapper.readTree(row.get(1, String::class.java)!!),
                            occurredAt = row.get(2, OffsetDateTime::class.java)!!.toInstant(),
                            nextAttemptAt = row.get(3, OffsetDateTime::class.java)!!.toInstant(),
                            attemptCount = row.get(4, Integer::class.java)!!.toInt(),
                        )
                    }?.singleOrNull()
            }
        }

    @Test
    @DisplayName("기록한 이벤트는 종류·발생 시각과 함께 바로 보낼 수 있게 저장되고 payload는 공통 형식을 따른다")
    fun recordsEventWithPayload() {
        val command = roleRevoked()

        val eventId = runBlocking { transactions.inTransaction { audit.record(command) } }

        val row = stored(eventId)!!
        assertThat(row.type).isEqualTo("ADMIN_ROLE_REVOKED")
        assertThat(row.occurredAt).isEqualTo(occurredAt)
        assertThat(row.nextAttemptAt).isEqualTo(occurredAt)
        assertThat(row.attemptCount).isZero()
        val payload = row.payload
        // jsonb는 키 순서를 보존하지 않는다. 순서는 의미가 없으니 키 집합만 본다.
        assertThat(payload.propertyNames().toList())
            .containsExactlyInAnyOrder("schemaVersion", "source", "actor", "target", "result", "requestId", "details")
        assertThat(payload["schemaVersion"].asInt()).isEqualTo(1)
        assertThat(payload["source"].asString()).isEqualTo("admin-api")
        assertThat(payload["actor"]["type"].asString()).isEqualTo("ADMIN")
        assertThat(payload["actor"]["id"].asString()).isEqualTo(command.actor.id.toString())
        assertThat(payload["target"]["type"].asString()).isEqualTo("ADMIN_ACCOUNT")
        assertThat(payload["target"]["id"].asString()).isEqualTo(command.target.id.toString())
        assertThat(payload["result"].asString()).isEqualTo("SUCCEEDED")
        assertThat(payload["requestId"].isNull).isTrue()
        assertThat(payload["details"].propertyNames().toList())
            .containsExactlyInAnyOrder("roleCode", "assignmentId", "revokedInvitationCount")
        assertThat(payload["details"]["roleCode"].asString()).isEqualTo("SUPERADMIN")
        assertThat(payload["details"]["revokedInvitationCount"].asInt()).isEqualTo(2)
    }

    /** 계약 표의 한 행. 행위자가 `null`이면 시스템 작업이다. */
    private data class ContractRow(
        val eventType: String,
        val actorId: UUID?,
        val target: AuditTarget,
        val details: AuditDetails,
        val expectedDetails: String,
    )

    @Test
    @DisplayName("종류마다 event_type, 행위자, 대상, details의 키·값이 계약 표와 같다")
    fun recordsEachTypeAsContract() {
        val admin = UUID.randomUUID()
        val invited = UUID.randomUUID()
        val id = UUID.randomUUID()
        val other = UUID.randomUUID()
        val account = AuditTarget.adminAccount(invited)
        val role = AdminRole.SUPERADMIN
        val restricted = """{"actionId":"$id","subjectProfileId":"$other","reportIds":["$id"]}"""
        val released = """{"actionId":"$id","reversesActionId":"$other","subjectProfileId":"$other","reportIds":[]}"""
        val rows =
            listOf(
                ContractRow("ADMIN_INVITED", admin, account, AuditDetails.AdminInvited(setOf(role)), """{"roleCodes":["SUPERADMIN"]}"""),
                // 최초 OWNER 발급은 시스템 작업이다.
                ContractRow(
                    "ADMIN_INVITED",
                    null,
                    account,
                    AuditDetails.AdminInvited(setOf(AdminRole.OWNER)),
                    """{"roleCodes":["OWNER"]}""",
                ),
                // 활성화와 비밀번호 재설정은 행위자와 대상이 같은 계정이다.
                ContractRow("ADMIN_ACTIVATED", invited, account, AuditDetails.AdminActivated(1), """{"revokedInvitationCount":1}"""),
                ContractRow("ADMIN_PASSWORD_RESET", invited, account, AuditDetails.AdminPasswordReset(2), """{"revokedSessionCount":2}"""),
                ContractRow(
                    "ADMIN_ROLE_GRANTED",
                    admin,
                    account,
                    AuditDetails.AdminRoleGranted(role, id),
                    """{"roleCode":"SUPERADMIN","assignmentId":"$id"}""",
                ),
                ContractRow(
                    "ADMIN_ROLE_REVOKED",
                    admin,
                    account,
                    AuditDetails.AdminRoleRevoked(role, id, 0),
                    """{"roleCode":"SUPERADMIN","assignmentId":"$id","revokedInvitationCount":0}""",
                ),
                // 운영 복구는 관리자 계정으로 식별한 행위자가 없어 시스템 작업으로 둔다.
                ContractRow(
                    "ADMIN_ACCESS_RECOVERED",
                    null,
                    account,
                    AuditDetails.AdminAccessRecovered(emailChanged = true, revokedSessionCount = 2, revokedLinkCount = 3),
                    """{"emailChanged":true,"revokedSessionCount":2,"revokedLinkCount":3}""",
                ),
            ) +
                listOf(AuditTargetType.PROFILE, AuditTargetType.POST, AuditTargetType.REPRESENTATIVE_REVIEW).flatMap { type ->
                    val target = AuditTarget(type, UUID.randomUUID())
                    listOf(
                        ContractRow(
                            "MODERATION_VISIBILITY_RESTRICTED",
                            admin,
                            target,
                            AuditDetails.ModerationVisibilityRestricted(id, other, listOf(id)),
                            restricted,
                        ),
                        ContractRow(
                            "MODERATION_VISIBILITY_RELEASED",
                            admin,
                            target,
                            AuditDetails.ModerationVisibilityReleased(id, other, other, emptyList()),
                            released,
                        ),
                    )
                }
        assertThat(rows.map { it.details.type }.toSet()).containsExactlyInAnyOrderElementsOf(AuditEventType.entries)

        rows.forEach { row ->
            val actor = row.actorId?.let(AuditActor::admin) ?: AuditActor.system()
            val eventId = runBlocking { audit.record(RecordAuditEventCommand(occurredAt, actor, row.target, row.details)) }

            val stored = stored(eventId)!!
            assertThat(stored.type).isEqualTo(row.eventType)
            val expectedActor = row.actorId?.let { """{"type":"ADMIN","id":"$it"}""" } ?: """{"type":"SYSTEM","id":null}"""
            assertThat(stored.payload["actor"]).isEqualTo(jsonMapper.readTree(expectedActor))
            assertThat(stored.payload["target"])
                .isEqualTo(jsonMapper.readTree("""{"type":"${row.target.type.name}","id":"${row.target.id}"}"""))
            assertThat(stored.payload["details"]).isEqualTo(jsonMapper.readTree(row.expectedDetails))
        }
        // 대상 유형 이름도 계약 값이다. ACCOUNT는 worker가 쓴다.
        assertThat(AuditTargetType.entries.map { it.name })
            .containsExactlyInAnyOrder("ADMIN_ACCOUNT", "PROFILE", "POST", "REPRESENTATIVE_REVIEW")
    }

    @Test
    @DisplayName("시스템 행위자는 id 없이 기록하고 초대의 초기 역할은 details의 roleCodes에 담는다")
    fun recordsSystemActorAndInvitedRoles() {
        val command =
            RecordAuditEventCommand(
                occurredAt,
                AuditActor.system(),
                AuditTarget.adminAccount(UUID.randomUUID()),
                AuditDetails.AdminInvited(setOf(AdminRole.OWNER)),
            )

        val eventId = runBlocking { audit.record(command) }

        val payload = stored(eventId)!!.payload
        assertThat(payload["actor"]["type"].asString()).isEqualTo("SYSTEM")
        assertThat(payload["actor"]["id"].isNull).isTrue()
        val roleCodes = payload["details"]["roleCodes"]
        assertThat((0 until roleCodes.size()).map { roleCodes[it].asString() }).containsExactly("OWNER")
    }

    @Test
    @DisplayName("호출한 쪽의 트랜잭션에 합류해, 그 업무 변경이 롤백되면 감사 이벤트도 남지 않는다")
    fun rollsBackWithCallerTransaction() {
        var eventId: UUID? = null

        runCatching {
            runBlocking {
                transactions.inTransaction {
                    eventId = audit.record(roleRevoked())
                    error("업무 변경 실패")
                }
            }
        }

        assertThat(eventId).isNotNull()
        assertThat(stored(eventId!!)).isNull()
    }

    @Test
    @DisplayName("요청 안에서 기록하면 payload의 requestId가 그 응답의 X-Request-Id와 같다")
    fun recordsRequestIdFromRequest() {
        val fixtures = AdminFixtures(database)
        val admin = runBlocking { fixtures.createAdmin() }
        val now = Instant.now().truncatedTo(ChronoUnit.MICROS)
        val session =
            runBlocking {
                fixtures.createSession(admin.id, now, now.plus(Duration.ofMinutes(30)), now.plus(Duration.ofHours(8)))
            }

        val result =
            WebTestClient
                .bindToServer()
                .baseUrl("http://localhost:$port")
                .build()
                .get()
                .uri("/api/v1/test-audit-probe")
                .cookie("plasurf_admin_session", session.token)
                .exchange()
                .expectStatus()
                .isOk
                .expectBody(String::class.java)
                .returnResult()

        val eventId = UUID.fromString(result.responseBody)
        val requestId = result.responseHeaders.getFirst("X-Request-Id")
        assertThat(stored(eventId)!!.payload["requestId"].asString()).isEqualTo(requestId)
    }

    private data class StoredEvent(
        val type: String,
        val payload: JsonNode,
        val occurredAt: Instant,
        val nextAttemptAt: Instant,
        val attemptCount: Int,
    )

    /** 요청 안에서 감사 이벤트를 기록하는 테스트 전용 경로. 이 기록을 쓰는 업무 API가 생기기 전이라 요청 ID 전달을 이것으로 확인한다. */
    @RestController
    class AuditProbeController(
        private val audit: RecordAuditEventUseCase,
    ) {
        @GetMapping("/test-audit-probe")
        suspend fun probe(): ResponseEntity<String> {
            val eventId =
                audit.record(
                    RecordAuditEventCommand(
                        Instant.parse("2026-12-15T05:00:00Z"),
                        AuditActor.system(),
                        AuditTarget.adminAccount(UUID.randomUUID()),
                        AuditDetails.AdminActivated(revokedInvitationCount = 0),
                    ),
                )
            return ResponseEntity.ok(eventId.toString())
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    class ProbeConfig {
        @Bean
        fun auditProbeController(audit: RecordAuditEventUseCase) = AuditProbeController(audit)
    }

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun database(registry: DynamicPropertyRegistry) = PostgresTestDatabase.registerR2dbc(registry)
    }
}
