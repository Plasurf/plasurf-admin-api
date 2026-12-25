package com.plasurf.adminapi.account.adapter.inbound.web

import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.shared.mail.MailDeliveryStatus
import com.plasurf.adminapi.shared.token.OneTimeToken
import com.plasurf.adminapi.support.AdminFixtures
import com.plasurf.adminapi.support.InvitationFixtures
import com.plasurf.adminapi.support.PostgresTestDatabase
import com.plasurf.adminapi.support.RecordingMailSender
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.reactive.server.WebTestClient
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

// 관리자 초대와 초대 링크 재발급을 실제 PostgreSQL(plasurf-infra 마이그레이션 적용)로 확인한다. 메일은 테스트용 발송기로 받는다.
// plasurf-docs design/api/admin.md "관리자 초대", "관리자 초대 링크 재발급", design/authentication.md "초대와 활성화",
// "관리자 이메일 링크"
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(RecordingMailSender.Config::class)
class AdminInvitationApiTest {
    @LocalServerPort
    private var port: Int = 0

    @Autowired
    private lateinit var database: R2dbcDatabase

    @Autowired
    private lateinit var jsonMapper: JsonMapper

    @Autowired
    private lateinit var mail: RecordingMailSender

    private val fixtures by lazy { AdminFixtures(database) }
    private val invitations by lazy { InvitationFixtures(database) }

    private fun superadmin() = runBlocking { fixtures.createAdmin(activeRoles = setOf(AdminRole.SUPERADMIN)) }

    private fun newEmail() = "invitee-${UUID.randomUUID()}@example.com"

    private fun call(
        method: HttpMethod,
        uri: String,
        token: String,
        body: String? = null,
        origin: String? = ALLOWED_ORIGIN,
    ) = WebTestClient
        .bindToServer()
        .baseUrl("http://localhost:$port")
        .responseTimeout(Duration.ofSeconds(30))
        .build()
        .method(method)
        .uri(uri)
        .cookie("plasurf_admin_session", token)
        .headers { headers -> origin?.let { headers.set(HttpHeaders.ORIGIN, it) } }
        .let { spec -> body?.let { spec.contentType(MediaType.APPLICATION_JSON).bodyValue(it) } ?: spec }
        .exchange()

    private fun invite(
        token: String,
        email: String,
        roleCodes: String = """["SUPERADMIN"]""",
    ) = call(HttpMethod.POST, "/api/v1/admin-invitations", token, """{"email":"$email","roleCodes":$roleCodes}""")

    private fun reissue(
        token: String,
        adminId: UUID,
    ) = call(HttpMethod.POST, "/api/v1/admins/$adminId/invitations", token)

    private fun WebTestClient.ResponseSpec.json(status: Int): JsonNode =
        jsonMapper.readTree(
            expectStatus()
                .isEqualTo(status)
                .expectHeader()
                .valueEquals(HttpHeaders.CACHE_CONTROL, "no-store, private")
                .expectBody()
                .returnResult()
                .responseBodyContent!!,
        )

    private fun WebTestClient.ResponseSpec.error(status: Int): JsonNode =
        jsonMapper.readTree(
            expectStatus()
                .isEqualTo(status)
                .expectBody()
                .returnResult()
                .responseBodyContent!!,
        )

    private fun account(email: String) = runBlocking { invitations.accountByEmail(email) }!!

    private fun tokens(adminId: UUID) = runBlocking { invitations.invitationTokensOf(adminId) }

    @Test
    @DisplayName("초대하면 201이고 초대 계정·역할·감사 이벤트를 남기며, 메일 접수가 확인되면 링크를 24시간 동안 활성화한다")
    fun invitesAndActivatesLink() {
        val actor = superadmin()
        val email = newEmail()

        val body = invite(fixtures.sessionOf(actor.id), "  ${email.uppercase()} ").json(201)

        val stored = account(email)
        assertThat(body["id"].asString()).isEqualTo(stored.id.toString())
        assertThat(body["email"].asString()).isEqualTo(email)
        assertThat(body["status"].asString()).isEqualTo("invited")
        assertThat((0 until body["roleCodes"].size()).map { body["roleCodes"][it].asString() }).containsExactly("SUPERADMIN")
        assertThat(body["invitationDelivery"]["status"].asString()).isEqualTo("accepted")
        assertThat(stored.status).isEqualTo("INVITED")
        assertThat(stored.passwordHash).startsWith("\$argon2id\$")
        val link = tokens(stored.id).single()
        assertThat(link.id).isEqualTo(stored.lastInvitationTokenId)
        assertThat(link.issuedBy).isEqualTo(actor.id)
        assertThat(link.activatedAt).isNotNull()
        assertThat(link.expiresAt).isEqualTo(link.activatedAt!!.plus(Duration.ofHours(24)))
        assertThat(body["invitation"]["issuedAt"].asString()).isEqualTo(link.issuedAt.toString())
        assertThat(body["invitation"]["expiresAt"].asString()).isEqualTo(link.expiresAt.toString())
        // 메일에는 토큰 원문을, 저장소에는 그 해시만 둔다.
        val message = mail.sentTo(email).single()
        val invitationLink = "$ALLOWED_ORIGIN/invitation#token=${mail.tokenSentTo(email)}"
        val wording =
            "Plasurf 관리자 계정에 초대되었습니다. 아래 버튼에서 비밀번호를 설정하면 계정이 활성화됩니다. " +
                "링크는 발송 후 24시간 동안 유효합니다. 예상하지 못한 초대라면 이 메일을 무시해 주세요."
        assertThat(message.subject).isEqualTo("[Plasurf 관리자] 관리자 계정 초대")
        assertThat(message.text).contains(wording, invitationLink)
        assertThat(message.html).contains(wording, "href=\"$invitationLink\"", ">비밀번호 설정</a>")
        assertThat(OneTimeToken.hashOf(mail.tokenSentTo(email))).isEqualTo(link.tokenHash)
        val roles = runBlocking { fixtures.roleAssignmentsOf(stored.id) }.single()
        assertThat(roles.roleCode).isEqualTo("SUPERADMIN")
        assertThat(roles.grantedBy).isEqualTo(actor.id)
        val event = runBlocking { fixtures.auditEventsFor(stored.id) }.single()
        assertThat(event.type).isEqualTo("ADMIN_INVITED")
        assertThat(event.payload).doesNotContain(email)
        val payload = jsonMapper.readTree(event.payload)
        assertThat(payload["details"]["roleCodes"][0].asString()).isEqualTo("SUPERADMIN")
    }

    @Test
    @DisplayName("메일이 실패하거나 접수를 확인하지 못해도 초대 계정은 남고, 링크는 활성화하지 않으며 발송 상태를 기록한다")
    fun keepsAccountWhenMailFails() {
        val token = fixtures.sessionOf(superadmin().id)
        val failed = newEmail()
        val unknown = newEmail()
        mail.nextResult(failed, MailDeliveryStatus.FAILED)
        mail.nextResult(unknown, MailDeliveryStatus.UNKNOWN)

        val failedBody = invite(token, failed).json(201)
        val unknownBody = invite(token, unknown).json(201)

        assertThat(failedBody["invitationDelivery"]["status"].asString()).isEqualTo("failed")
        assertThat(failedBody["invitation"].isNull).isTrue()
        assertThat(unknownBody["invitationDelivery"]["status"].asString()).isEqualTo("unknown")
        assertThat(tokens(account(failed).id).single().activatedAt).isNull()
        assertThat(account(failed).deliveryStatus).isEqualTo("FAILED")
        assertThat(account(unknown).deliveryStatus).isEqualTo("UNKNOWN")
    }

    @Test
    @DisplayName("이미 쓰는 이메일(대소문자 무관)은 409 ADMIN_EMAIL_IN_USE이고 메일을 보내지 않으며, 동시에 같은 이메일을 초대해도 하나만 만든다")
    fun rejectsEmailInUse() {
        val token = fixtures.sessionOf(superadmin().id)
        val email = newEmail()
        invite(token, email).json(201)

        val body = invite(token, email.uppercase()).error(409)
        val concurrentEmail = newEmail()
        val statuses =
            runBlocking(Dispatchers.IO) {
                List(4) { async { invite(token, concurrentEmail).returnResult(String::class.java).status.value() } }.awaitAll()
            }

        assertThat(body["code"].asString()).isEqualTo("ADMIN_EMAIL_IN_USE")
        assertThat(mail.sentTo(email)).hasSize(1)
        assertThat(statuses.sorted()).containsExactly(201, 409, 409, 409)
        assertThat(runBlocking { invitations.accountsWithEmail(concurrentEmail) }).isEqualTo(1)
    }

    @Test
    @DisplayName(
        "roleCodes가 비면 ADMIN_INVALID·REQUIRED, OWNER·알 수 없는 값은 UNSUPPORTED_VALUE, 중복은 DUPLICATE, 형식이 틀리면 VALIDATION_FAILED이고 계정을 만들지 않는다",
    )
    fun rejectsInvalidRequest() {
        val token = fixtures.sessionOf(superadmin().id)
        val email = newEmail()

        fun errorOf(body: String) =
            call(HttpMethod.POST, "/api/v1/admin-invitations", token, body).error(400).let { error ->
                val fields = error["fieldErrors"]
                listOf(error["code"].asString()) +
                    if (fields == null ||
                        fields.isNull
                    ) {
                        emptyList()
                    } else {
                        (0 until fields.size()).map { "${fields[it]["field"].asString()}:${fields[it]["code"].asString()}" }
                    }
            }

        assertThat(errorOf("""{"email":"$email","roleCodes":[]}""")).containsExactly("ADMIN_INVALID", "roleCodes:REQUIRED")
        listOf("""["OWNER"]""", """["superadmin"]""", """["SUPERADMIN","OWNER"]""").forEach {
            assertThat(errorOf("""{"email":"$email","roleCodes":$it}"""))
                .`as`(it)
                .containsExactly("ADMIN_INVALID", "roleCodes:UNSUPPORTED_VALUE")
        }
        assertThat(errorOf("""{"email":"$email","roleCodes":["SUPERADMIN","SUPERADMIN"]}"""))
            .containsExactly("ADMIN_INVALID", "roleCodes:DUPLICATE")
        assertThat(errorOf("""{"email":"$email","roleCodes":["OWNER","OWNER"]}"""))
            .containsExactly("ADMIN_INVALID", "roleCodes:UNSUPPORTED_VALUE", "roleCodes:DUPLICATE")
        listOf(
            """{"email":"$email","roleCodes":[1]}""",
            """{"email":"$email","roleCodes":"SUPERADMIN"}""",
            """{"email":"$email"}""",
            """{"roleCodes":["SUPERADMIN"]}""",
            """{"email":1,"roleCodes":["SUPERADMIN"]}""",
            """{"email":"not-an-email","roleCodes":["SUPERADMIN"]}""",
            // 형식 오류와 값 오류(REQUIRED, UNSUPPORTED_VALUE)가 함께 있으면 형식 오류만 알린다.
            """{"email":1,"roleCodes":[]}""",
            """{"email":1,"roleCodes":["OWNER"]}""",
        ).forEach { assertThat(errorOf(it)).`as`(it).containsExactly("VALIDATION_FAILED") }
        assertThat(runBlocking { invitations.accountsWithEmail(email) }).isZero()
        assertThat(mail.sentTo(email)).isEmpty()
    }

    @Test
    @DisplayName("관리자 관리 권한이 없으면 초대·재발급 모두 403이고, Origin이 없으면 403이다")
    fun requiresPermissionAndOrigin() {
        val noRoleToken = fixtures.sessionOf(runBlocking { fixtures.createAdmin(activeRoles = emptySet()) }.id)
        val email = newEmail()

        assertThat(invite(noRoleToken, email).error(403)["code"].asString()).isEqualTo("FORBIDDEN")
        assertThat(reissue(noRoleToken, UUID.randomUUID()).error(403)["code"].asString()).isEqualTo("FORBIDDEN")
        val withoutOrigin =
            call(
                HttpMethod.POST,
                "/api/v1/admin-invitations",
                fixtures.sessionOf(superadmin().id),
                """{"email":"$email","roleCodes":["SUPERADMIN"]}""",
                origin = null,
            )
        assertThat(withoutOrigin.error(403)["code"].asString()).isEqualTo("FORBIDDEN")
        assertThat(runBlocking { invitations.accountsWithEmail(email) }).isZero()
    }

    @Test
    @DisplayName("재발급은 202이고 새 링크의 접수가 확인되면 이전 링크를 폐기하고 새 링크를 활성화한다")
    fun reissueReplacesActiveLink() {
        val actor = superadmin()
        val token = fixtures.sessionOf(actor.id)
        val email = newEmail()
        val adminId = UUID.fromString(invite(token, email).json(201)["id"].asString())

        val body = reissue(token, adminId).json(202)

        assertThat(body["invitationDelivery"]["status"].asString()).isEqualTo("accepted")
        val (old, new) = tokens(adminId)
        assertThat(old.revokedAt).isNotNull()
        assertThat(new.activatedAt).isNotNull()
        assertThat(new.revokedAt).isNull()
        assertThat(account(email).lastInvitationTokenId).isEqualTo(new.id)
        assertThat(OneTimeToken.hashOf(mail.tokenSentTo(email))).isEqualTo(new.tokenHash)
    }

    @Test
    @DisplayName("재발급 메일이 실패하면 이전 활성 링크는 원래 만료 시각까지 그대로 쓸 수 있다")
    fun failedReissueKeepsActiveLink() {
        val token = fixtures.sessionOf(superadmin().id)
        val email = newEmail()
        val adminId = UUID.fromString(invite(token, email).json(201)["id"].asString())
        val active = tokens(adminId).single()
        mail.nextResult(email, MailDeliveryStatus.FAILED)

        val body = reissue(token, adminId).json(202)

        assertThat(body["invitationDelivery"]["status"].asString()).isEqualTo("failed")
        val (old, new) = tokens(adminId)
        assertThat(old.id).isEqualTo(active.id)
        assertThat(old.revokedAt).isNull()
        assertThat(old.expiresAt).isEqualTo(active.expiresAt)
        assertThat(new.activatedAt).isNull()
        // 목록에는 여전히 이전 링크가 보인다.
        val detail = call(HttpMethod.GET, "/api/v1/admins/$adminId", token).json(200)
        assertThat(detail["invitation"]["expiresAt"].asString()).isEqualTo(active.expiresAt.toString())
    }

    @Test
    @DisplayName("활성 계정에 재발급하면 409 ADMIN_NOT_INVITED, 없는 계정은 404다")
    fun reissueRejectsActiveOrMissing() {
        val token = fixtures.sessionOf(superadmin().id)
        val active = superadmin()

        assertThat(reissue(token, active.id).error(409)["code"].asString()).isEqualTo("ADMIN_NOT_INVITED")
        assertThat(reissue(token, UUID.randomUUID()).error(404)["code"].asString()).isEqualTo("NOT_FOUND")
        assertThat(tokens(active.id)).isEmpty()
    }

    // 발송은 트랜잭션 밖이라 그사이 발급자의 역할이 바뀔 수 있다. 결과를 반영할 때 발급자 권한을 다시 본다.
    @Test
    @DisplayName("발송하는 동안 발급자가 초대 권한을 잃으면 접수돼도 링크를 활성화하지 않는다")
    fun doesNotActivateWhenIssuerLosesPermission() {
        val actor = superadmin()
        val email = newEmail()
        mail.duringNextSend(email) { invitations.revokeAllRolesDirectly(actor.id) }

        val body = invite(fixtures.sessionOf(actor.id), email).json(201)

        // 응답 요약은 발급자 권한으로 다시 읽어서, 권한을 잃은 뒤에는 403일 수도 있다. 저장 상태로 확인한다.
        assertThat(body.isMissingNode).isFalse()
        assertThat(tokens(account(email).id).single().activatedAt).isNull()
        assertThat(account(email).deliveryStatus).isEqualTo("ACCEPTED")
    }

    // 늦게 받은 결과가 더 최근 시도를 덮어쓰지 않는지 본다.
    @Test
    @DisplayName("발송하는 동안 재발급이 시작되면 먼저 보낸 시도의 결과는 반영하지 않는다")
    fun ignoresStaleResult() {
        val token = fixtures.sessionOf(superadmin().id)
        val other = fixtures.sessionOf(superadmin().id)
        val email = newEmail()
        mail.duringNextSend(email) {
            mail.nextResult(email, MailDeliveryStatus.FAILED)
            val adminId = invitations.accountByEmail(email)!!.id
            // 발송 훅은 서버 요청 처리 중에 돈다. 막히는 HTTP 호출은 I/O 스레드로 옮긴다.
            withContext(Dispatchers.IO) { reissue(other, adminId).expectStatus().isAccepted }
        }

        invite(token, email).expectStatus().isCreated

        val (first, second) = tokens(account(email).id)
        assertThat(first.activatedAt).isNull()
        assertThat(first.revokedAt).isNotNull()
        assertThat(second.activatedAt).isNull()
        assertThat(account(email).lastInvitationTokenId).isEqualTo(second.id)
        assertThat(account(email).deliveryStatus).isEqualTo("FAILED")
    }

    @Test
    @DisplayName("시작 1분이 지난 PENDING은 상세에서 unknown이고 updatedAt은 시작 1분 뒤이며, 그 전의 PENDING은 pending이다")
    fun showsStalePendingAsUnknown() {
        val token = fixtures.sessionOf(superadmin().id)
        val stale = runBlocking { fixtures.createAdmin(activeRoles = setOf(AdminRole.SUPERADMIN)) }
        val fresh = runBlocking { fixtures.createAdmin(activeRoles = setOf(AdminRole.SUPERADMIN)) }
        val startedAt = Instant.now().minus(Duration.ofMinutes(2)).truncatedTo(ChronoUnit.MICROS)
        runBlocking {
            invitations.setDelivery(stale.id, "PENDING", startedAt)
            invitations.setDelivery(fresh.id, "PENDING", Instant.now())
        }

        val delivery = call(HttpMethod.GET, "/api/v1/admins/${stale.id}", token).json(200)["invitationDelivery"]
        assertThat(delivery["status"].asString()).isEqualTo("unknown")
        assertThat(Instant.parse(delivery["updatedAt"].asString())).isEqualTo(startedAt.plus(Duration.ofMinutes(1)))
        assertThat(call(HttpMethod.GET, "/api/v1/admins/${fresh.id}", token).json(200)["invitationDelivery"]["status"].asString())
            .isEqualTo("pending")
    }

    companion object {
        private const val ALLOWED_ORIGIN = "https://admin.plasurf.com"

        @JvmStatic
        @DynamicPropertySource
        fun database(registry: DynamicPropertyRegistry) = PostgresTestDatabase.registerR2dbc(registry)
    }
}
