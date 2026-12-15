package com.plasurf.adminapi.account.adapter.inbound.web

import com.plasurf.adminapi.auth.domain.AdminAccountStatus
import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.support.AdminFixtures
import com.plasurf.adminapi.support.PostgresTestDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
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
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.reactive.server.WebTestClient
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

// 관리자 역할 부여·해제를 실제 PostgreSQL(plasurf-infra 마이그레이션 적용)로 확인한다.
// plasurf-docs design/api/admin.md "관리자 역할 부여", "관리자 역할 해제", policies/product-policy.md "관리자 계정과 역할",
// "초대 발급자의 권한 변경", design/data-model.md admin_role_assignments, CONTRACT-GAP(#30, #41)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AdminRoleChangeApiTest {
    @LocalServerPort
    private var port: Int = 0

    @Autowired
    private lateinit var database: R2dbcDatabase

    @Autowired
    private lateinit var jsonMapper: JsonMapper

    private val fixtures by lazy { AdminFixtures(database) }

    private fun superadmin() = runBlocking { fixtures.createAdmin(activeRoles = setOf(AdminRole.SUPERADMIN)) }

    private fun noRole() = runBlocking { fixtures.createAdmin(activeRoles = emptySet()) }

    private fun sessionOf(adminId: UUID): String {
        val now = Instant.now().truncatedTo(ChronoUnit.MICROS)
        return runBlocking { fixtures.createSession(adminId, now, now.plus(Duration.ofMinutes(30)), now.plus(Duration.ofHours(8))).token }
    }

    private fun call(
        method: HttpMethod,
        uri: String,
        token: String,
        origin: String? = ALLOWED_ORIGIN,
    ) = WebTestClient
        .bindToServer()
        .baseUrl("http://localhost:$port")
        .build()
        .method(method)
        .uri(uri)
        .cookie("plasurf_admin_session", token)
        .headers { headers -> origin?.let { headers.set(HttpHeaders.ORIGIN, it) } }
        .exchange()

    private fun grant(
        targetId: UUID,
        token: String,
        roleCode: String = "SUPERADMIN",
    ) = call(HttpMethod.PUT, "/api/v1/admins/$targetId/roles/$roleCode", token)

    private fun revoke(
        targetId: UUID,
        token: String,
        roleCode: String = "SUPERADMIN",
    ) = call(HttpMethod.DELETE, "/api/v1/admins/$targetId/roles/$roleCode", token)

    private fun WebTestClient.ResponseSpec.expectNoContent() {
        expectStatus().isNoContent.expectHeader().valueEquals(HttpHeaders.CACHE_CONTROL, "no-store, private")
    }

    private fun WebTestClient.ResponseSpec.expectError(
        status: Int,
        code: String,
    ) {
        expectStatus()
            .isEqualTo(status)
            .expectBody()
            .jsonPath("$.code")
            .isEqualTo(code)
    }

    private fun assignments(adminId: UUID) = runBlocking { fixtures.roleAssignmentsOf(adminId) }

    private fun activeRoles(adminId: UUID) = assignments(adminId).filter { it.revokedAt == null }.map { it.roleCode }.toSet()

    private fun audits(adminId: UUID) = runBlocking { fixtures.auditEventsFor(adminId) }

    private fun payload(event: AdminFixtures.StoredAuditEvent): JsonNode = jsonMapper.readTree(event.payload)

    /** 공유 OWNER 계정의 SUPERADMIN을 테스트에 필요한 상태로 맞춘다. */
    private fun ownerWithSuperadmin(present: Boolean): AdminFixtures.CreatedAdmin {
        val owner = runBlocking { fixtures.activeOwner() }
        val has = AdminRole.SUPERADMIN.name in activeRoles(owner.id)
        if (has != present) {
            val token = sessionOf(owner.id)
            if (present) grant(owner.id, token).expectNoContent() else revoke(owner.id, token).expectNoContent()
        }
        return owner
    }

    @Test
    @DisplayName("SUPERADMIN이 다른 관리자에게 SUPERADMIN을 부여하면 204이고 부여자·시각이 담긴 이력 행과 감사 이벤트가 남는다")
    fun grantCreatesAssignmentAndAudit() {
        val actor = superadmin()
        val target = noRole()

        grant(target.id, sessionOf(actor.id)).expectNoContent()

        val assignment = assignments(target.id).single()
        assertThat(assignment.roleCode).isEqualTo("SUPERADMIN")
        assertThat(assignment.grantedBy).isEqualTo(actor.id)
        assertThat(assignment.revokedAt).isNull()
        val event = audits(target.id).single()
        assertThat(event.type).isEqualTo("ADMIN_ROLE_GRANTED")
        assertThat(event.occurredAt).isEqualTo(assignment.grantedAt)
        val payload = payload(event)
        assertThat(payload["actor"]["id"].asString()).isEqualTo(actor.id.toString())
        assertThat(payload["target"]["id"].asString()).isEqualTo(target.id.toString())
        assertThat(payload["details"]["roleCode"].asString()).isEqualTo("SUPERADMIN")
        assertThat(payload["details"]["assignmentId"].asString()).isEqualTo(assignment.id.toString())
        assertThat(payload["requestId"].asString()).isNotBlank()
    }

    @Test
    @DisplayName("이미 가진 역할의 부여와 갖지 않은 역할의 해제는 바꾸지 않고 204이며 감사 이벤트를 남기지 않는다")
    fun unchangedRequestsLeaveNoTrace() {
        val token = sessionOf(superadmin().id)
        val holder = superadmin()
        val bare = noRole()

        grant(holder.id, token).expectNoContent()
        revoke(bare.id, token).expectNoContent()

        assertThat(assignments(holder.id)).hasSize(1)
        assertThat(assignments(bare.id)).isEmpty()
        assertThat(audits(holder.id)).isEmpty()
        assertThat(audits(bare.id)).isEmpty()
    }

    @Test
    @DisplayName("해제하면 해제자·시각을 남기고, 다시 부여하면 새 이력 행이 생긴다")
    fun revokeThenRegrant() {
        val actor = superadmin()
        val token = sessionOf(actor.id)
        val target = superadmin()

        revoke(target.id, token).expectNoContent()
        grant(target.id, token).expectNoContent()

        val history = assignments(target.id).sortedBy { it.grantedAt }
        assertThat(history).hasSize(2)
        assertThat(history[0].revokedBy).isEqualTo(actor.id)
        assertThat(history[0].revokedAt).isNotNull()
        assertThat(history[1].revokedAt).isNull()
        assertThat(history[1].grantedBy).isEqualTo(actor.id)
        val events = audits(target.id)
        assertThat(events.map { it.type }).containsExactly("ADMIN_ROLE_REVOKED", "ADMIN_ROLE_GRANTED")
        assertThat(payload(events[0])["details"]["assignmentId"].asString()).isEqualTo(history[0].id.toString())
        assertThat(events[0].occurredAt).isEqualTo(history[0].revokedAt)
    }

    @Test
    @DisplayName("해제로 관리자 관리 권한을 모두 잃으면 그 관리자가 발급한 미사용 초대 링크를 폐기하고 수를 감사 이벤트에 담는다")
    fun revokeDropsUnusedInvitationsOfIssuer() {
        val token = sessionOf(superadmin().id)
        val issuer = superadmin()
        val otherIssuer = superadmin()
        val t = Instant.parse("2026-12-10T00:00:00Z")
        val links =
            runBlocking {
                val invitee = fixtures.createAdmin(status = AdminAccountStatus.INVITED)
                val pendingInvitee = fixtures.createAdmin(status = AdminAccountStatus.INVITED)
                val acceptedInvitee = fixtures.createAdmin()
                mapOf(
                    "active" to fixtures.createInvitationLink(invitee.id, t, t, t.plus(Duration.ofHours(24)), issuer.id),
                    "pending" to fixtures.createInvitationLink(pendingInvitee.id, t, null, null, issuer.id),
                    "consumed" to
                        fixtures.createInvitationLink(acceptedInvitee.id, t, t, t.plus(Duration.ofHours(24)), issuer.id, consumedAt = t),
                    "otherIssuer" to fixtures.createInvitationLink(pendingInvitee.id, t.plusSeconds(1), null, null, otherIssuer.id),
                )
            }

        revoke(issuer.id, token).expectNoContent()

        val revokedAt = runBlocking { links.mapValues { (_, id) -> fixtures.tokenRevokedAt(id) } }
        assertThat(revokedAt["active"]).isNotNull()
        assertThat(revokedAt["pending"]).isNotNull()
        assertThat(revokedAt["consumed"]).isNull()
        assertThat(revokedAt["otherIssuer"]).isNull()
        assertThat(revokedAt["active"]).isEqualTo(assignments(issuer.id).single().revokedAt)
        assertThat(payload(audits(issuer.id).single())["details"]["revokedInvitationCount"].asInt()).isEqualTo(2)
    }

    @Test
    @DisplayName("OWNER는 자신의 SUPERADMIN을 부여·해제할 수 있고, 해제해도 OWNER로 초대 권한이 남아 초대 링크를 유지한다")
    fun ownerChangesOwnSuperadmin() {
        val owner = ownerWithSuperadmin(present = false)
        val token = sessionOf(owner.id)
        val invitee = runBlocking { fixtures.createAdmin(status = AdminAccountStatus.INVITED) }
        val t = Instant.parse("2026-12-11T00:00:00Z")
        val link = runBlocking { fixtures.createInvitationLink(invitee.id, t, t, t.plus(Duration.ofHours(24)), owner.id) }

        grant(owner.id, token).expectNoContent()
        assertThat(activeRoles(owner.id)).containsExactlyInAnyOrder("OWNER", "SUPERADMIN")
        revoke(owner.id, token).expectNoContent()

        assertThat(activeRoles(owner.id)).containsExactly("OWNER")
        assertThat(runBlocking { fixtures.tokenRevokedAt(link) }).isNull()
        val revoked = audits(owner.id).last()
        assertThat(revoked.type).isEqualTo("ADMIN_ROLE_REVOKED")
        assertThat(payload(revoked)["details"]["revokedInvitationCount"].asInt()).isZero()
    }

    @Test
    @DisplayName("OWNER는 다른 SUPERADMIN의 역할을 회수할 수 있다")
    fun ownerRevokesOtherSuperadmin() {
        val owner = ownerWithSuperadmin(present = false)
        val target = superadmin()

        revoke(target.id, sessionOf(owner.id)).expectNoContent()

        assertThat(activeRoles(target.id)).isEmpty()
    }

    @Test
    @DisplayName("OWNER가 아닌 SUPERADMIN은 OWNER 계정의 역할을 바꿀 수 없고 자기 SUPERADMIN도 해제할 수 없다")
    fun superadminCannotTouchOwnerOrItself() {
        val owner = ownerWithSuperadmin(present = true)
        val actor = superadmin()
        val token = sessionOf(actor.id)

        revoke(owner.id, token).expectError(403, "FORBIDDEN")
        ownerWithSuperadmin(present = false)
        grant(owner.id, token).expectError(403, "FORBIDDEN")
        revoke(actor.id, token).expectError(403, "FORBIDDEN")

        assertThat(activeRoles(owner.id)).containsExactly("OWNER")
        assertThat(activeRoles(actor.id)).containsExactly("SUPERADMIN")
        assertThat(audits(actor.id)).isEmpty()
    }

    @Test
    @DisplayName("관리자 관리 권한이 없으면 대상이 있든 없든 403이고, 권한이 있으면 없는 대상은 404다")
    fun permissionBeforeExistence() {
        val noRoleToken = sessionOf(noRole().id)
        val target = noRole()
        val missing = UUID.randomUUID()
        val token = sessionOf(superadmin().id)

        grant(target.id, noRoleToken).expectError(403, "FORBIDDEN")
        grant(missing, noRoleToken).expectError(403, "FORBIDDEN")
        revoke(missing, noRoleToken).expectError(403, "FORBIDDEN")
        grant(missing, token).expectError(404, "NOT_FOUND")
        revoke(missing, token).expectError(404, "NOT_FOUND")

        assertThat(assignments(target.id)).isEmpty()
    }

    @Test
    @DisplayName("OWNER를 포함해 SUPERADMIN이 아닌 roleCode와 UUID가 아닌 adminId는 400 VALIDATION_FAILED다")
    fun rejectsInvalidPath() {
        val token = sessionOf(superadmin().id)
        val target = noRole()

        listOf("OWNER", "superadmin", "UNKNOWN").forEach { code ->
            grant(target.id, token, code).expectError(400, "VALIDATION_FAILED")
            revoke(target.id, token, code).expectError(400, "VALIDATION_FAILED")
        }
        call(HttpMethod.PUT, "/api/v1/admins/not-a-uuid/roles/SUPERADMIN", token).expectError(400, "VALIDATION_FAILED")

        assertThat(assignments(target.id)).isEmpty()
    }

    @Test
    @DisplayName("Origin이 없거나 다르면 403이고 역할을 바꾸지 않는다")
    fun requiresAllowedOrigin() {
        val token = sessionOf(superadmin().id)
        val target = noRole()

        call(HttpMethod.PUT, "/api/v1/admins/${target.id}/roles/SUPERADMIN", token, origin = null).expectError(403, "FORBIDDEN")
        call(HttpMethod.PUT, "/api/v1/admins/${target.id}/roles/SUPERADMIN", token, origin = "https://evil.example")
            .expectError(403, "FORBIDDEN")

        assertThat(assignments(target.id)).isEmpty()
    }

    @Test
    @DisplayName("해제한 역할은 대상의 다음 요청 권한 판정에 바로 적용된다")
    fun revokeAppliesToNextRequest() {
        val target = superadmin()
        val targetToken = sessionOf(target.id)
        call(HttpMethod.GET, "/api/v1/admins/${target.id}", targetToken).expectStatus().isOk

        revoke(target.id, sessionOf(superadmin().id)).expectNoContent()

        call(HttpMethod.GET, "/api/v1/admins/${target.id}", targetToken).expectError(403, "FORBIDDEN")
    }

    // 대상 계정 행을 잠그지 않으면 두 요청이 모두 "아직 없음"을 읽고, 활성 역할 고유 인덱스 위반으로 하나가 500이 된다.
    @Test
    @DisplayName("같은 대상에 동시에 같은 역할을 부여하면 이력 행과 감사 이벤트는 하나다")
    fun concurrentGrantsAreSerialized() {
        val tokens = List(4) { sessionOf(superadmin().id) }
        val target = noRole()

        runBlocking(Dispatchers.IO) {
            tokens.map { token -> async { grant(target.id, token).expectNoContent() } }.awaitAll()
        }

        assertThat(assignments(target.id)).hasSize(1)
        assertThat(audits(target.id)).hasSize(1)
    }

    // 동시 요청 테스트는 타이밍에 기대므로, 잠금을 직접 쥐고 요청이 기다리는지 본다.
    @Test
    @DisplayName("다른 트랜잭션이 대상 계정 행을 잠그고 있으면 부여 요청은 기다렸다가 커밋된 최신 역할로 판정한다")
    fun waitsForAccountLock() {
        val token = sessionOf(superadmin().id)
        val target = noRole()

        runBlocking {
            suspendTransaction(db = database) {
                exec("SELECT id FROM admin_accounts WHERE id = CAST(? AS uuid) FOR UPDATE", target.id)
                val request = async(Dispatchers.IO) { grant(target.id, token).expectNoContent() }
                delay(1_000)
                assertThat(request.isCompleted).`as`("잠금이 풀리기 전에 끝나면 안 된다").isFalse()
                exec(
                    "INSERT INTO admin_role_assignments (id, admin_account_id, role_code, granted_at) " +
                        "VALUES (CAST(? AS uuid), CAST(? AS uuid), 'SUPERADMIN', now())",
                    UUID.randomUUID(),
                    target.id,
                )
                request
            }
        }.let { runBlocking { it.await() } }

        assertThat(assignments(target.id)).hasSize(1)
        assertThat(audits(target.id)).isEmpty()
    }

    private suspend fun exec(
        sql: String,
        vararg args: UUID,
    ) {
        TransactionManager.current().exec(sql, args.map { TextColumnType() to it.toString() })
    }

    companion object {
        private const val ALLOWED_ORIGIN = "https://admin.plasurf.com"

        @JvmStatic
        @DynamicPropertySource
        fun database(registry: DynamicPropertyRegistry) = PostgresTestDatabase.registerR2dbc(registry)
    }
}
