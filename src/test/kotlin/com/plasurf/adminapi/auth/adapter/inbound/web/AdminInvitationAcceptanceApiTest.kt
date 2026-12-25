package com.plasurf.adminapi.auth.adapter.inbound.web

import com.plasurf.adminapi.auth.domain.AdminAccountStatus
import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.shared.token.OneTimeToken
import com.plasurf.adminapi.support.AdminFixtures
import com.plasurf.adminapi.support.InvitationFixtures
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
import org.springframework.http.MediaType
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.reactive.server.WebTestClient
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.security.SecureRandom
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

// 초대 링크 사전 확인과 초대 수락을 실제 PostgreSQL(plasurf-infra 마이그레이션 적용)로 확인한다.
// plasurf-docs design/api/admin.md "초대·비밀번호 재설정 링크 사전 확인", "초대 수락과 비밀번호 설정",
// design/authentication.md "초대와 활성화" 3, design/api/README.md "비밀번호와 사용자명 오류"
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AdminInvitationAcceptanceApiTest {
    @LocalServerPort
    private var port: Int = 0

    @Autowired
    private lateinit var database: R2dbcDatabase

    @Autowired
    private lateinit var jsonMapper: JsonMapper

    private val fixtures by lazy { AdminFixtures(database) }
    private val invitations by lazy { InvitationFixtures(database) }
    private val random = SecureRandom()

    private val password = "correct horse battery staple"

    private fun post(
        uri: String,
        body: String,
        headers: Map<String, String> = emptyMap(),
    ) = WebTestClient
        .bindToServer()
        .baseUrl("http://localhost:$port")
        .build()
        .post()
        .uri(uri)
        .headers { h -> headers.forEach { (k, v) -> h.set(k, v) } }
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(body)
        .exchange()

    private fun validate(
        token: String,
        purpose: String = "invitation",
    ) = post("/api/v1/auth/link-validations", """{"purpose":"$purpose","token":"$token"}""")

    private fun accept(
        token: String,
        password: String = this.password,
    ) = post("/api/v1/auth/invitation-acceptances", jsonMapper.writeValueAsString(mapOf("token" to token, "password" to password)))

    private fun WebTestClient.ResponseSpec.body(status: Int): JsonNode =
        jsonMapper.readTree(
            expectStatus()
                .isEqualTo(status)
                .expectHeader()
                .valueEquals(HttpHeaders.CACHE_CONTROL, "no-store, private")
                .expectBody()
                .returnResult()
                .responseBodyContent ?: ByteArray(0),
        )

    private fun WebTestClient.ResponseSpec.code(status: Int): String = body(status)["code"].asString()

    private data class Invitation(
        val adminId: UUID,
        val email: String,
        val token: String,
        val linkId: UUID,
        val expiresAt: Instant,
    )

    /**
     * 초대 계정과 그 링크. [issuer]가 없으면 최초 OWNER 시스템 발급처럼 발급자가 없는 링크다.
     * 기본은 접수 확인 뒤 활성화해 아직 쓸 수 있는 링크다.
     */
    private fun invitation(
        issuer: UUID? = runBlocking { fixtures.createAdmin(activeRoles = setOf(AdminRole.SUPERADMIN)) }.id,
        activated: Boolean = true,
        expiresAt: Instant = Instant.now().plus(Duration.ofHours(23)).truncatedTo(ChronoUnit.MICROS),
        consumed: Boolean = false,
        revoked: Boolean = false,
    ): Invitation {
        val account = runBlocking { fixtures.createAdmin(status = AdminAccountStatus.INVITED, emailLocalPart = "invitee") }
        val token = OneTimeToken.generate()
        val now = Instant.now().truncatedTo(ChronoUnit.MICROS)
        val linkId =
            runBlocking {
                fixtures.createInvitationLink(
                    adminId = account.id,
                    issuedAt = now.minusSeconds(60),
                    activatedAt = if (activated) now.minusSeconds(55) else null,
                    expiresAt = if (activated) expiresAt else null,
                    issuedBy = issuer,
                    consumedAt = if (consumed) now else null,
                    revokedAt = if (revoked) now else null,
                    tokenHash = token.hash,
                )
            }
        return Invitation(account.id, account.email, token.value, linkId, expiresAt)
    }

    @Test
    @DisplayName("쓸 수 있는 초대 링크를 사전 확인하면 200과 만료 시각·초대 이메일을 돌려주고 링크는 그대로다")
    fun validatesUsableLink() {
        val invited = invitation()

        val body = validate(invited.token).body(200)

        assertThat(body["expiresAt"].asString()).isEqualTo(invited.expiresAt.toString())
        assertThat(body["email"].asString()).isEqualTo(invited.email)
        assertThat(runBlocking { invitations.invitationTokensOf(invited.adminId) }.single().revokedAt).isNull()
        validate(invited.token).expectStatus().isOk
    }

    @Test
    @DisplayName("없거나 형식이 틀리거나 미활성·만료·사용·폐기된 링크, 활성 계정, 발급자 권한 상실, 재설정 용도는 모두 404 LINK_INVALID다")
    fun rejectsUnusableLinks() {
        val lostIssuer = runBlocking { fixtures.createAdmin(activeRoles = setOf(AdminRole.SUPERADMIN)) }
        val issuerLost = invitation(issuer = lostIssuer.id)
        runBlocking { invitations.revokeAllRolesDirectly(lostIssuer.id) }
        val activeAccount = invitation()
        runBlocking { invitations.markActive(activeAccount.adminId) }

        val cases =
            mapOf(
                "없는 토큰" to OneTimeToken.generate().value,
                "형식이 틀린 토큰" to "not-a-token",
                "미활성" to invitation(activated = false).token,
                "만료" to invitation(expiresAt = Instant.now().minusSeconds(1).truncatedTo(ChronoUnit.MICROS)).token,
                "사용" to invitation(consumed = true).token,
                "폐기" to invitation(revoked = true).token,
                "활성 계정" to activeAccount.token,
                "발급자 권한 상실" to issuerLost.token,
            )
        cases.forEach { (name, token) ->
            assertThat(validate(token).code(404)).`as`("사전 확인: $name").isEqualTo("LINK_INVALID")
            assertThat(accept(token).code(404)).`as`("수락: $name").isEqualTo("LINK_INVALID")
        }
        assertThat(validate(invitation().token, purpose = "passwordReset").code(404)).isEqualTo("LINK_INVALID")
    }

    @Test
    @DisplayName("용도나 토큰이 형식에 맞지 않으면 400 VALIDATION_FAILED다")
    fun rejectsMalformedRequests() {
        listOf(
            """{"purpose":"reset","token":"x"}""",
            """{"token":"x"}""",
            """{"purpose":"invitation"}""",
            """{"purpose":"invitation","token":1}""",
        ).forEach { assertThat(post("/api/v1/auth/link-validations", it).code(400)).`as`(it).isEqualTo("VALIDATION_FAILED") }
        listOf("""{"token":"x"}""", """{"password":"$password"}""", """{"token":"x","password":1}""").forEach {
            assertThat(post("/api/v1/auth/invitation-acceptances", it).code(400)).`as`(it).isEqualTo("VALIDATION_FAILED")
        }
    }

    @Test
    @DisplayName("수락하면 204이고 계정이 활성화되며 링크를 소비하고 다른 미사용 초대 링크를 폐기한 뒤, 새 비밀번호로 로그인할 수 있다")
    fun acceptsInvitation() {
        val invited = invitation()
        val other = runBlocking { fixtures.createInvitationLink(invited.adminId, Instant.now(), null, null, null) }

        accept(invited.token)
            .expectStatus()
            .isNoContent
            .expectHeader()
            .valueEquals(HttpHeaders.CACHE_CONTROL, "no-store, private")

        val stored = runBlocking { invitations.accountByEmail(invited.email) }!!
        assertThat(stored.status).isEqualTo("ACTIVE")
        assertThat(stored.passwordHash).startsWith("\$argon2id\$")
        val links = runBlocking { invitations.invitationTokensOf(invited.adminId) }.associateBy { it.id }
        assertThat(links.getValue(invited.linkId).revokedAt).isNull()
        assertThat(links.getValue(other).revokedAt).isNotNull()
        assertThat(runBlocking { invitations.consumedAt(invited.linkId) }).isNotNull()
        val event = runBlocking { fixtures.auditEventsFor(invited.adminId) }.single()
        assertThat(event.type).isEqualTo("ADMIN_ACTIVATED")
        assertThat(event.payload).doesNotContain(invited.email)
        val payload = jsonMapper.readTree(event.payload)
        assertThat(payload["details"]["revokedInvitationCount"].asInt()).isEqualTo(1)
        // 활성화의 행위자와 대상은 초대받은 관리자 자신이다.
        assertThat(payload["actor"]["type"].asString()).isEqualTo("ADMIN")
        assertThat(payload["actor"]["id"].asString()).isEqualTo(invited.adminId.toString())
        assertThat(payload["target"]["type"].asString()).isEqualTo("ADMIN_ACCOUNT")
        // 같은 링크는 다시 쓸 수 없다.
        assertThat(accept(invited.token).code(404)).isEqualTo("LINK_INVALID")
        assertThat(validate(invited.token).code(404)).isEqualTo("LINK_INVALID")
        // 정한 비밀번호로 로그인한다.
        val ip = "10.${random.nextInt(256)}.${random.nextInt(256)}.${random.nextInt(1, 255)}"
        post(
            "/api/v1/auth/session",
            jsonMapper.writeValueAsString(mapOf("email" to invited.email, "password" to password)),
            mapOf(HttpHeaders.ORIGIN to "https://admin.plasurf.com", "X-Forwarded-For" to "$ip, 35.191.0.1"),
        ).expectStatus().isOk
    }

    @Test
    @DisplayName("비밀번호가 짧거나 길거나 차단 목록에 있으면 400 PASSWORD_INVALID이고, 같은 링크로 다시 제출할 수 있다")
    fun rejectsWeakPasswordsAndKeepsLink() {
        val invited = invitation()

        listOf("a".repeat(14) to "TOO_SHORT", "a".repeat(129) to "TOO_LONG", "FILMS+PIC+GALERIES" to "BLOCKED").forEach { (pw, code) ->
            val body = accept(invited.token, pw).body(400)
            assertThat(body["code"].asString()).isEqualTo("PASSWORD_INVALID")
            assertThat(body["fieldErrors"][0]["field"].asString()).isEqualTo("password")
            assertThat(body["fieldErrors"][0]["code"].asString()).`as`(code).isEqualTo(code)
        }

        assertThat(runBlocking { invitations.accountByEmail(invited.email) }!!.status).isEqualTo("INVITED")
        accept(invited.token).expectStatus().isNoContent
    }

    @Test
    @DisplayName("최초 OWNER처럼 발급자가 없는 시스템 발급 링크는 발급자 확인 없이 수락한다")
    fun acceptsSystemIssuedLink() {
        val invited = invitation(issuer = null)

        accept(invited.token).expectStatus().isNoContent

        assertThat(runBlocking { invitations.accountByEmail(invited.email) }!!.status).isEqualTo("ACTIVE")
    }

    @Test
    @DisplayName("같은 링크로 동시에 수락하면 하나만 204이고 나머지는 404다")
    fun concurrentAcceptancesAreSerialized() {
        val invited = invitation()

        val statuses =
            runBlocking(Dispatchers.IO) {
                List(4) { async { accept(invited.token).returnResult(String::class.java).status.value() } }.awaitAll()
            }

        assertThat(statuses.sorted()).containsExactly(204, 404, 404, 404)
        assertThat(runBlocking { fixtures.auditEventsFor(invited.adminId) }).hasSize(1)
    }

    // 동시 요청 테스트는 타이밍에 기대므로, 계정 행 잠금을 직접 쥐고 그사이 링크가 쓰이게 한다. 잠근 뒤 다시 확인하지 않으면
    // 수락은 낡은 확인 결과로 쓰기를 시도해 서버 오류(500)가 된다.
    @Test
    @DisplayName("다른 트랜잭션이 계정 행을 잠근 채 링크를 써 버리면, 기다리던 수락은 잠금 뒤 다시 확인해 404다")
    fun rechecksAfterAccountLock() {
        val invited = invitation()

        val status =
            runBlocking {
                suspendTransaction(db = database) {
                    exec("SELECT id FROM admin_accounts WHERE id = CAST(? AS uuid) FOR UPDATE", invited.adminId)
                    val request = async(Dispatchers.IO) { accept(invited.token).returnResult(String::class.java).status.value() }
                    delay(1_500)
                    assertThat(request.isCompleted).`as`("잠금이 풀리기 전에 끝나면 안 된다").isFalse()
                    exec("UPDATE admin_account_tokens SET consumed_at = now() WHERE id = CAST(? AS uuid)", invited.linkId)
                    request
                }
            }.let { runBlocking { it.await() } }

        assertThat(status).isEqualTo(404)
        assertThat(runBlocking { invitations.accountByEmail(invited.email) }!!.status).isEqualTo("INVITED")
    }

    private suspend fun exec(
        sql: String,
        vararg args: UUID,
    ) {
        TransactionManager.current().exec(sql, args.map { TextColumnType() to it.toString() })
    }

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun database(registry: DynamicPropertyRegistry) = PostgresTestDatabase.registerR2dbc(registry)
    }
}
