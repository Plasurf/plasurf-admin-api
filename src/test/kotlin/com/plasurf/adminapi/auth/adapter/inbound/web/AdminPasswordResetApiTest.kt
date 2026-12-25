package com.plasurf.adminapi.auth.adapter.inbound.web

import com.plasurf.adminapi.auth.adapter.outbound.crypto.Argon2PasswordHashAdapter
import com.plasurf.adminapi.auth.application.port.outbound.LoginThrottleKeyPort
import com.plasurf.adminapi.auth.domain.AdminAccountStatus
import com.plasurf.adminapi.auth.domain.SourceAddress
import com.plasurf.adminapi.shared.token.OneTimeToken
import com.plasurf.adminapi.support.AdminFixtures
import com.plasurf.adminapi.support.InvitationFixtures
import com.plasurf.adminapi.support.PasswordResetFixtures
import com.plasurf.adminapi.support.PostgresTestDatabase
import com.plasurf.adminapi.support.awaitBlockedByThisTransaction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

// 재설정 링크 사전 확인과 재설정을 실제 PostgreSQL(plasurf-infra 마이그레이션 적용)로 확인한다.
// plasurf-docs design/api/admin.md "관리자 비밀번호 재설정", "초대·비밀번호 재설정 링크 사전 확인",
// design/authentication.md "관리자 비밀번호 재설정"
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AdminPasswordResetApiTest {
    @LocalServerPort
    private var port: Int = 0

    @Autowired
    private lateinit var database: R2dbcDatabase

    @Autowired
    private lateinit var jsonMapper: JsonMapper

    @Autowired
    private lateinit var throttleKeys: LoginThrottleKeyPort

    private val fixtures by lazy { AdminFixtures(database) }
    private val accounts by lazy { InvitationFixtures(database) }
    private val resets by lazy { PasswordResetFixtures(database) }
    private val client by lazy { WebTestClient.bindToServer().baseUrl("http://localhost:$port").build() }
    private val random = SecureRandom()

    /** 로그인 실패의 출처 집계가 테스트끼리 섞이지 않게 하는 임의 접속 출처. */
    private val clientIp = "10.${random.nextInt(256)}.${random.nextInt(256)}.${random.nextInt(1, 255)}"

    private fun post(
        path: String,
        body: Map<String, Any?>,
    ) = client
        .post()
        .uri("/api/v1/auth/$path")
        .header(HttpHeaders.ORIGIN, "https://admin.plasurf.com")
        .header("X-Forwarded-For", "$clientIp, 35.191.0.1")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(jsonMapper.writeValueAsString(body))
        .exchange()

    private fun reset(
        token: String,
        password: String = NEW_PASSWORD,
    ) = post("password-resets", mapOf("token" to token, "password" to password))

    private fun validate(
        token: String,
        purpose: String = "passwordReset",
    ) = post("link-validations", mapOf("purpose" to purpose, "token" to token))

    private fun signIn(
        email: String,
        password: String,
    ) = post("session", mapOf("email" to email, "password" to password))

    private fun WebTestClient.ResponseSpec.status(): Int = returnResult(String::class.java).status.value()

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

    private fun sessionStatus(token: String): Int =
        client
            .get()
            .uri("/api/v1/me")
            .header(HttpHeaders.COOKIE, "plasurf_admin_session=$token")
            .exchange()
            .status()

    private fun admin(
        status: AdminAccountStatus = AdminAccountStatus.ACTIVE,
        password: String? = null,
    ) = runBlocking { fixtures.createAdmin(status = status, password = password) }

    private fun link(adminId: UUID) = runBlocking { resets.createLink(adminId) }

    @Test
    @DisplayName("재설정하면 204이고 링크 소비·모든 세션 폐기·감사 이벤트를 남기며, 새 비밀번호로만 로그인할 수 있다")
    fun resetsPassword() {
        val admin = admin(password = OLD_PASSWORD)
        val sessions = List(2) { fixtures.sessionOf(admin.id) }
        val earlier = Instant.now().minusSeconds(600).truncatedTo(ChronoUnit.MICROS)
        val alreadyRevoked =
            runBlocking {
                fixtures.createSession(
                    admin.id,
                    earlier,
                    earlier.plusSeconds(1_800),
                    earlier.plusSeconds(28_800),
                    revokedAt = earlier,
                )
            }
        val other = admin()
        val otherSession = fixtures.sessionOf(other.id)
        assertThat(sessions.map(::sessionStatus)).containsOnly(200)
        val link = link(admin.id)

        reset(link.token)
            .expectStatus()
            .isNoContent
            .expectHeader()
            .valueEquals(HttpHeaders.CACHE_CONTROL, "no-store, private")

        assertThat(sessions.map(::sessionStatus)).containsOnly(401)
        assertThat(sessionStatus(otherSession)).isEqualTo(200)
        assertThat(runBlocking { fixtures.loadSession(alreadyRevoked.id) }.revokedAt).isEqualTo(earlier)
        assertThat(runBlocking { resets.linksOf(admin.id) }.single().consumedAt).isNotNull()
        val event = runBlocking { fixtures.auditEventsFor(admin.id) }.single()
        assertThat(event.type).isEqualTo("ADMIN_PASSWORD_RESET")
        assertThat(event.payload).doesNotContain(admin.email)
        val payload = jsonMapper.readTree(event.payload)
        assertThat(payload["details"]["revokedSessionCount"].asInt()).isEqualTo(2)
        assertThat(payload["actor"]["id"].asString()).isEqualTo(admin.id.toString())
        assertThat(reset(link.token).code(404)).isEqualTo("LINK_INVALID")
        assertThat(signIn(admin.email, OLD_PASSWORD).status()).isEqualTo(401)
        assertThat(signIn(admin.email, NEW_PASSWORD).status()).isEqualTo(200)
    }

    @Test
    @DisplayName("쓸 수 있는 재설정 링크를 사전 확인하면 200과 만료 시각만 주고(이메일 없음) 링크는 그대로다")
    fun validatesUsableLink() {
        val admin = admin()
        val link = link(admin.id)

        val body = validate(link.token).body(200)

        val stored = runBlocking { resets.linksOf(admin.id) }.single()
        assertThat(body["expiresAt"].asString()).isEqualTo(stored.expiresAt.toString())
        assertThat(body.has("email")).isFalse()
        assertThat(stored.consumedAt).isNull()
    }

    @Test
    @DisplayName("없거나 형식이 틀리거나 만료·사용·폐기된 링크, 활성이 아닌 계정, 용도가 다른 링크는 모두 404 LINK_INVALID다")
    fun rejectsUnusableLinks() {
        val now = Instant.now()
        val cases =
            runBlocking {
                mapOf(
                    "없는 토큰" to OneTimeToken.generate().value,
                    "형식이 틀린 토큰" to "not-a-token",
                    "만료" to resets.createLink(admin().id, expiresAt = now.minusSeconds(1)).token,
                    "사용" to resets.createLink(admin().id, consumedAt = now).token,
                    "폐기" to resets.createLink(admin().id, revokedAt = now).token,
                    "초대 상태 계정" to resets.createLink(admin(AdminAccountStatus.INVITED).id).token,
                )
            }

        cases.forEach { (name, token) ->
            assertThat(validate(token).code(404)).`as`("사전 확인: $name").isEqualTo("LINK_INVALID")
            assertThat(reset(token).code(404)).`as`("재설정: $name").isEqualTo("LINK_INVALID")
        }
        val resetToken = link(admin().id).token
        assertThat(validate(resetToken, purpose = "invitation").code(404)).isEqualTo("LINK_INVALID")
        val acceptance = post("invitation-acceptances", mapOf("token" to resetToken, "password" to NEW_PASSWORD))
        assertThat(acceptance.code(404)).isEqualTo("LINK_INVALID")
    }

    @Test
    @DisplayName("비밀번호 정책을 어기면 400 PASSWORD_INVALID이고 같은 링크로 다시 제출할 수 있다. 필드가 빠지면 VALIDATION_FAILED다")
    fun rejectsWeakPasswordAndKeepsLink() {
        val token = link(admin().id).token

        val body = reset(token, "a".repeat(14)).body(400)

        assertThat(body["code"].asString()).isEqualTo("PASSWORD_INVALID")
        assertThat(body["fieldErrors"][0]["code"].asString()).isEqualTo("TOO_SHORT")
        listOf(mapOf("token" to token), mapOf("password" to NEW_PASSWORD), mapOf("token" to token, "password" to 1)).forEach {
            assertThat(post("password-resets", it).code(400)).isEqualTo("VALIDATION_FAILED")
        }
        assertThat(reset(token).status()).isEqualTo(204)
    }

    @Test
    @DisplayName("같은 링크로 동시에 재설정하면 하나만 204이고 나머지는 404다")
    fun concurrentResetsAreSerialized() {
        val admin = admin()
        val token = link(admin.id).token

        val statuses = runBlocking(Dispatchers.IO) { List(4) { async { reset(token).status() } }.awaitAll() }

        assertThat(statuses.sorted()).containsExactly(204, 404, 404, 404)
        assertThat(runBlocking { fixtures.auditEventsFor(admin.id) }).hasSize(1)
    }

    @Test
    @DisplayName("기다리는 사이 링크가 폐기되면 계정 행을 잠근 뒤 다시 확인해 404이고 비밀번호는 그대로다")
    fun rechecksLinkAfterAccountLock() {
        val admin = admin()
        val link = link(admin.id)

        val status =
            whileAccountLocked(admin.id, { reset(link.token).status() }) {
                exec("UPDATE admin_account_tokens SET revoked_at = now() WHERE id = CAST(? AS uuid)", link.id.toString())
            }

        assertThat(status).isEqualTo(404)
        assertThat(runBlocking { accounts.accountByEmail(admin.email) }!!.passwordHash).isEqualTo("fixture-not-a-hash")
    }

    @Test
    @DisplayName("옛 비밀번호로 로그인하는 사이 비밀번호가 재설정되면 그 로그인은 401이고 세션이 남지 않는다")
    fun signInRacingWithResetLeavesNoSession() {
        val admin = admin(password = OLD_PASSWORD)
        val newHash = runBlocking { Argon2PasswordHashAdapter().hash(NEW_PASSWORD) }

        val status =
            whileAccountLocked(admin.id, { signIn(admin.email, OLD_PASSWORD).status() }) {
                exec("UPDATE admin_accounts SET password_hash = ? WHERE id = CAST(? AS uuid)", newHash, admin.id.toString())
            }

        assertThat(status).isEqualTo(401)
        assertThat(runBlocking { fixtures.sessionsOf(admin.id) }).isEmpty()
    }

    @Test
    @DisplayName("같은 계정의 로그인과 재설정이 겹치면 어느 쪽이 먼저든 교착 없이 끝나고, 옛 비밀번호로 만든 세션이 남지 않는다")
    fun signInAndResetDoNotDeadlock() {
        listOf(true to 200, false to 401).forEach { (signInFirst, signInStatus) ->
            val admin = admin(password = OLD_PASSWORD)
            signIn(admin.email, "wrong password").expectStatus().isUnauthorized
            val token = link(admin.id).token
            val signIn = { signIn(admin.email, OLD_PASSWORD).status() }
            val reset = { reset(token).status() }

            val (first, second) =
                whileAccountLocked(admin.id, if (signInFirst) listOf(signIn, reset) else listOf(reset, signIn))

            assertThat(if (signInFirst) first to second else second to first).isEqualTo(signInStatus to 204)
            assertThat(runBlocking { fixtures.sessionsOf(admin.id) }.filter { (_, session) -> session.revokedAt == null }).isEmpty()
            assertThat(signIn(admin.email, NEW_PASSWORD).status()).isEqualTo(200)
        }
    }

    @Test
    @DisplayName("재설정하면 이메일 단위 로그인 차단이 풀려 새 비밀번호로 바로 로그인되고, 접속 출처 집계는 남는다")
    fun clearsAccountLoginThrottle() {
        val admin = admin(password = OLD_PASSWORD)
        repeat(5) { signIn(admin.email, "wrong password").expectStatus().isUnauthorized }
        assertThat(signIn(admin.email, OLD_PASSWORD).code(429)).isEqualTo("LOGIN_RATE_LIMITED")
        val link = link(admin.id)
        val keys = throttleKeys.keysOf(admin.email, SourceAddress.resolve(emptyList(), clientIp))

        // 정책을 어긴 제출은 비밀번호를 저장하지 않으므로 차단도 풀지 않는다.
        assertThat(reset(link.token, "short").code(400)).isEqualTo("PASSWORD_INVALID")
        assertThat(runBlocking { fixtures.throttleRows(keys.account) }.single().penaltyLevel).isEqualTo(1)

        reset(link.token).expectStatus().isNoContent

        assertThat(runBlocking { fixtures.throttleRows(keys.account) }).isEmpty()
        assertThat(runBlocking { fixtures.throttleRows(keys.source) }).hasSize(1)
        assertThat(signIn(admin.email, NEW_PASSWORD).status()).isEqualTo(200)
    }

    /** 계정 행을 잠근 채 [requests]를 차례로 줄 세운 뒤 잠금을 풀고, 같은 순서로 상태 코드를 돌려준다. */
    private fun whileAccountLocked(
        adminId: UUID,
        requests: List<() -> Int>,
    ): List<Int> =
        runBlocking {
            val outer: CoroutineScope = this
            suspendTransaction(db = database) {
                exec("SELECT id FROM admin_accounts WHERE id = CAST(? AS uuid) FOR UPDATE", adminId.toString())
                requests.fold(emptyList<Deferred<Int>>()) { queued, request ->
                    (queued + outer.async(Dispatchers.IO) { request() }).also { awaitBlockedByThisTransaction(*it.toTypedArray()) }
                }
            }.awaitAll()
        }

    /** 계정 행을 잠근 트랜잭션에서 [request]가 기다리게 해 두고 [change]를 커밋한 뒤, 요청의 상태 코드를 돌려준다. */
    private fun whileAccountLocked(
        adminId: UUID,
        request: () -> Int,
        change: suspend () -> Unit,
    ): Int =
        runBlocking {
            val outer: CoroutineScope = this
            val pending: Deferred<Int> =
                suspendTransaction(db = database) {
                    exec("SELECT id FROM admin_accounts WHERE id = CAST(? AS uuid) FOR UPDATE", adminId.toString())
                    val started = outer.async(Dispatchers.IO) { request() }
                    awaitBlockedByThisTransaction(started)
                    change()
                    started
                }
            pending.await()
        }

    private suspend fun exec(
        sql: String,
        vararg args: String,
    ) {
        TransactionManager.current().exec(sql, args.map { TextColumnType() to it })
    }

    companion object {
        private const val OLD_PASSWORD = "correct horse battery staple"
        private const val NEW_PASSWORD = "violet kettle orbits quietly"

        @JvmStatic
        @DynamicPropertySource
        fun database(registry: DynamicPropertyRegistry) = PostgresTestDatabase.registerR2dbc(registry)
    }
}
