package com.plasurf.adminapi.auth.adapter.inbound.web

import com.plasurf.adminapi.auth.application.port.outbound.PasswordResetRequestKeyPort
import com.plasurf.adminapi.auth.application.port.outbound.PasswordResetRequestLogPort
import com.plasurf.adminapi.auth.domain.PasswordResetRequestKeys
import com.plasurf.adminapi.auth.domain.PasswordResetRequestScope
import com.plasurf.adminapi.auth.domain.SourceAddress
import com.plasurf.adminapi.shared.mail.MailMessage
import com.plasurf.adminapi.shared.token.OneTimeToken
import com.plasurf.adminapi.support.AdminFixtures
import com.plasurf.adminapi.support.PasswordResetFixtures
import com.plasurf.adminapi.support.PostgresTestDatabase
import com.plasurf.adminapi.support.RecordingMailSender
import com.plasurf.adminapi.support.awaitBlockedByThisTransaction
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.jetbrains.exposed.v1.r2dbc.transactions.suspendTransaction
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.reactive.server.WebTestClient
import tools.jackson.databind.json.JsonMapper
import java.security.SecureRandom
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

// 재설정 요청의 응답·한도·링크 발급을 실제 PostgreSQL(plasurf-infra 마이그레이션 적용)로 확인한다.
// plasurf-docs design/api/admin.md "관리자 비밀번호 재설정 요청", design/authentication.md "비밀번호 재설정 요청 한도"
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(RecordingMailSender.Config::class)
class AdminPasswordResetRequestApiTest {
    @LocalServerPort
    private var port: Int = 0

    @Autowired
    private lateinit var database: R2dbcDatabase

    @Autowired
    private lateinit var jsonMapper: JsonMapper

    @Autowired
    private lateinit var mail: RecordingMailSender

    @Autowired
    private lateinit var requestKeys: PasswordResetRequestKeyPort

    @Autowired
    private lateinit var requestLog: PasswordResetRequestLogPort

    private val fixtures by lazy { AdminFixtures() }
    private val resets by lazy { PasswordResetFixtures() }
    private val client by lazy { WebTestClient.bindToServer().baseUrl("http://localhost:$port").build() }
    private val random = SecureRandom()

    /** 출처 집계가 테스트끼리 섞이지 않게 하는 임의 접속 출처. */
    private fun randomIp() = "10.${random.nextInt(256)}.${random.nextInt(256)}.${random.nextInt(1, 255)}"

    private fun unknownEmail() = "nobody-${UUID.randomUUID()}@example.com"

    private fun requestBody(
        body: String,
        ip: String,
    ) = client
        .post()
        .uri("/api/v1/auth/password-reset-requests")
        .header("X-Forwarded-For", "$ip, 35.191.0.1")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(body)
        .exchange()

    private fun request(
        email: String,
        ip: String = randomIp(),
    ) = requestBody(jsonMapper.writeValueAsString(mapOf("email" to email)), ip)

    private fun WebTestClient.ResponseSpec.accepted() =
        expectStatus()
            .isAccepted
            .expectHeader()
            .valueEquals(HttpHeaders.CACHE_CONTROL, "no-store, private")
            .expectBody()
            .isEmpty

    private fun keysOf(
        email: String,
        ip: String,
    ): PasswordResetRequestKeys = requestKeys.keysOf(email, SourceAddress.resolve(emptyList(), ip))

    /** 발송은 응답과 따로 돌아 [count]통이 올 때까지 기다린다. */
    private fun mailsTo(
        email: String,
        count: Int,
    ): List<MailMessage> =
        runBlocking {
            withTimeout(10_000) {
                while (mail.sentTo(email).size < count) delay(20)
            }
            mail.sentTo(email)
        }

    @Test
    @DisplayName("활성 관리자가 요청하면 202이고, 30분짜리 링크를 해시로 저장해 등록 이메일로 관리자 웹 링크를 보낸다")
    fun sendsResetLink() {
        val admin = runBlocking { fixtures.createAdmin() }

        request("  ${admin.email.uppercase()} ").accepted()

        val message = mailsTo(admin.email, 1).single()
        val token = mail.resetTokenIn(message)
        val resetLink = "https://admin.plasurf.com/password-reset/confirm#token=$token"
        assertThat(message.subject).isEqualTo("[Plasurf 관리자] 비밀번호 재설정")
        // 계약의 평문 본문. plasurf-docs design/authentication.md "관리자 이메일 링크"
        assertThat(message.text).isEqualTo(
            """
            Plasurf 관리자 계정의 비밀번호 재설정 요청을 받았습니다.

            아래 링크에서 새 비밀번호를 설정해 주세요. 링크는 30분 동안 유효하며 한 번만 사용할 수 있습니다.

            $resetLink

            요청하지 않았다면 이 메일을 무시해 주세요. 비밀번호는 바뀌지 않습니다.
            """.trimIndent(),
        )
        assertThat(message.html).containsSubsequence(
            "<p>Plasurf 관리자 계정의 비밀번호 재설정 요청을 받았습니다.</p>",
            "<p>아래 링크에서 새 비밀번호를 설정해 주세요. 링크는 30분 동안 유효하며 한 번만 사용할 수 있습니다.</p>",
            "href=\"$resetLink\"",
            ">새 비밀번호 설정</a>",
            "<p>요청하지 않았다면 이 메일을 무시해 주세요. 비밀번호는 바뀌지 않습니다.</p>",
        )
        val link = runBlocking { resets.linksOf(admin.id) }.single()
        assertThat(link.tokenHash).isEqualTo(OneTimeToken.hashOf(token))
        assertThat(link.expiresAt).isEqualTo(link.issuedAt.plus(Duration.ofMinutes(30)))
        assertThat(link.activatedAt).isNull()
        assertThat(link.issuedBy).isNull()
    }

    @Test
    @DisplayName("다시 요청하면 이전 미사용 링크를 폐기해 쓸 수 있는 링크가 하나만 남는다")
    fun reissueRevokesPreviousLink() {
        val admin = runBlocking { fixtures.createAdmin() }

        request(admin.email).accepted()
        mailsTo(admin.email, 1)
        request(admin.email).accepted()
        val latest = mail.resetTokenIn(mailsTo(admin.email, 2).last())

        val (first, second) = runBlocking { resets.linksOf(admin.id) }
        assertThat(first.revokedAt).isEqualTo(second.issuedAt)
        assertThat(second.revokedAt).isNull()
        assertThat(second.tokenHash).isEqualTo(OneTimeToken.hashOf(latest))
    }

    @Test
    @DisplayName("없는 계정도 같은 202이고 출처와 이메일에 한 건씩 관리자 영역으로 기록한다")
    fun unknownAccountLooksTheSame() {
        val email = unknownEmail()
        val ip = randomIp()

        request(email, ip).accepted()

        val keys = keysOf(email, ip)
        assertThat(runBlocking { resets.requestsWith(keys.source) }).containsExactly("ADMIN" to "SOURCE")
        assertThat(runBlocking { resets.requestsWith(keys.email) }).containsExactly("ADMIN" to "EMAIL")
    }

    @Test
    @DisplayName("같은 출처의 동시 요청도 10번까지만 202이고, 넘으면 429 PASSWORD_RESET_RATE_LIMITED와 Retry-After이며 기록하지 않는다")
    fun limitsSource() {
        val ip = randomIp()

        val statuses =
            runBlocking(Dispatchers.IO) {
                List(14) { async { request(unknownEmail(), ip).returnResult(String::class.java).status.value() } }.awaitAll()
            }

        assertThat(statuses.groupingBy { it }.eachCount()).isEqualTo(mapOf(202 to 10, 429 to 4))
        val rejected = unknownEmail()
        val response =
            request(rejected, ip)
                .expectStatus()
                .isEqualTo(429)
                .expectHeader()
                .valueEquals(HttpHeaders.CACHE_CONTROL, "no-store, private")
                .expectBody()
                .returnResult()
        assertThat(jsonMapper.readTree(response.responseBodyContent)["code"].asString()).isEqualTo("PASSWORD_RESET_RATE_LIMITED")
        assertThat(response.responseHeaders.getFirst(HttpHeaders.RETRY_AFTER)!!.toInt()).isBetween(3_500, 3_600)
        val keys = keysOf(rejected, ip)
        assertThat(runBlocking { resets.requestsWith(keys.source) }).hasSize(10)
        assertThat(runBlocking { resets.requestsWith(keys.email) }).isEmpty()
    }

    @Test
    @DisplayName("메일 발송이 멈춰 있어도 202를 먼저 응답한다")
    fun respondsWithoutWaitingForMail() {
        val admin = runBlocking { fixtures.createAdmin() }
        val gate = CompletableDeferred<Unit>()
        var finished = false
        mail.duringNextSend(admin.email) {
            gate.await()
            finished = true
        }

        try {
            // 응답이 발송을 기다리면 여기서 WebTestClient의 응답 제한 시간을 넘겨 실패한다.
            request(admin.email).accepted()
            mailsTo(admin.email, 1)
            assertThat(finished).isFalse()
        } finally {
            gate.complete(Unit)
        }
    }

    @Test
    @DisplayName("같은 이메일은 출처가 달라도 3번까지만 기록하고, 넘으면 같은 202이며 출처에는 기록한다")
    fun limitsEmail() {
        val admin = runBlocking { fixtures.createAdmin() }
        repeat(3) { request(admin.email).accepted() }
        mailsTo(admin.email, 3)
        val ip = randomIp()

        request(admin.email, ip).accepted()

        val keys = keysOf(admin.email, ip)
        assertThat(runBlocking { resets.requestsWith(keys.source) }).hasSize(1)
        assertThat(runBlocking { resets.requestsWith(keys.email) }).hasSize(3)
        // 넘은 요청이 발송을 맡기지 않는 것은 AdminPasswordResetRequestServiceTest가 확인한다.
    }

    // 동시 요청 테스트는 타이밍에 기대므로, 집계 잠금을 직접 쥐고 그사이 한도가 차게 한다.
    @Test
    @DisplayName("앞선 요청이 집계 잠금을 쥐고 있으면 끝날 때까지 기다렸다가 그 기록까지 세서, 출처는 429, 이메일은 발송 생략이다")
    fun waitsForEarlierRequestOfSameScope() {
        val sourceIp = randomIp()
        val sourceKey = keysOf("x", sourceIp).source
        val admin = runBlocking { fixtures.createAdmin() }
        val emailKey = keysOf(admin.email, sourceIp).email

        val sourceStatus = whileScopeLocked(PasswordResetRequestScope.SOURCE, sourceKey) { request(unknownEmail(), sourceIp) }
        val emailStatus = whileScopeLocked(PasswordResetRequestScope.EMAIL, emailKey) { request(admin.email) }

        assertThat(sourceStatus).isEqualTo(429)
        assertThat(emailStatus).isEqualTo(202)
        assertThat(runBlocking { resets.requestsWith(sourceKey) }).hasSize(10)
        assertThat(runBlocking { resets.requestsWith(emailKey) }).hasSize(3)
    }

    /** [scope]의 잠금을 쥔 트랜잭션에서 [send]가 기다리게 해 두고, 한도만큼 기록해 커밋한 뒤 요청의 상태 코드를 돌려준다. */
    private fun whileScopeLocked(
        scope: PasswordResetRequestScope,
        key: ByteArray,
        send: () -> WebTestClient.ResponseSpec,
    ): Int =
        runBlocking {
            val outer = this
            suspendTransaction(db = database) {
                requestLog.lock(scope, key)
                val pending = outer.async(Dispatchers.IO) { send().returnResult(String::class.java).status.value() }
                awaitBlockedByThisTransaction(pending)
                repeat(scope.limit) { requestLog.record(scope, key, Instant.now().truncatedTo(ChronoUnit.MICROS)) }
                pending
            }.await()
        }

    @Test
    @DisplayName("이메일이 없거나 형식이 틀리면 400 VALIDATION_FAILED이고 집계하지 않는다")
    fun rejectsInvalidEmail() {
        val ip = randomIp()

        listOf("{}", """{"email":null}""", """{"email":1}""", """{"email":" "}""", """{"email":"not-an-email"}""").forEach { body ->
            val response =
                requestBody(body, ip)
                    .expectStatus()
                    .isBadRequest
                    .expectBody()
                    .returnResult()
            assertThat(jsonMapper.readTree(response.responseBodyContent)["code"].asString()).`as`(body).isEqualTo("VALIDATION_FAILED")
        }

        assertThat(runBlocking { resets.requestsWith(keysOf("x", ip).source) }).isEmpty()
    }

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun database(registry: DynamicPropertyRegistry) = PostgresTestDatabase.registerR2dbc(registry)
    }
}
