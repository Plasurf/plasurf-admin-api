package com.plasurf.adminapi.auth.adapter.inbound.web

import com.plasurf.adminapi.auth.application.port.outbound.LoginThrottleKeyPort
import com.plasurf.adminapi.auth.domain.AdminAccountStatus
import com.plasurf.adminapi.auth.domain.AdminSessionToken
import com.plasurf.adminapi.auth.domain.SourceAddress
import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.support.AdminFixtures
import com.plasurf.adminapi.support.PostgresTestDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.reactive.server.WebTestClient
import java.time.Duration
import java.time.Instant
import java.util.UUID

// 로그인부터 세션 확인까지 실제 PostgreSQL(plasurf-infra 마이그레이션 적용)로 확인한다.
// plasurf-docs design/api/admin.md "관리자 로그인", design/authentication.md "로그인 실패 제한",
// infrastructure/deployment.md "쿠키와 요청 출처 검증"
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AdminSignInApiTest {
    @LocalServerPort
    private var port: Int = 0

    @Autowired
    private lateinit var database: R2dbcDatabase

    private val fixtures by lazy { AdminFixtures(database) }

    private fun client() = WebTestClient.bindToServer().baseUrl("http://localhost:$port").build()

    @Autowired
    private lateinit var throttleKeys: LoginThrottleKeyPort

    /**
     * 테스트마다 다른 접속 출처. 모든 테스트가 같은 연결 주소(127.0.0.1)에서 오므로, 출처 집계가 테스트끼리 섞이지 않게
     * 로드밸런서가 붙이는 모양(클라이언트, 로드밸런서)의 X-Forwarded-For를 보낸다.
     */
    private val clientIp = "10.${random.nextInt(256)}.${random.nextInt(256)}.${random.nextInt(1, 255)}"

    private fun signIn(body: String) =
        client()
            .post()
            .uri("/api/v1/auth/session")
            .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
            .header("X-Forwarded-For", "$clientIp, 35.191.0.1")
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue(body)
            .exchange()

    private fun json(
        email: String,
        password: String,
    ) = """{"email":"$email","password":"$password"}"""

    @Test
    @DisplayName("맞는 이메일과 비밀번호면 200 AdminSessionView와 세션 쿠키를 주고, 그 쿠키로 내 계정을 조회할 수 있다")
    fun signInIssuesSessionCookie() {
        val admin = runBlocking { fixtures.createAdmin(password = PASSWORD, revokedRoles = setOf(AdminRole.OWNER)) }
        val before = Instant.now()

        val result =
            signIn(json(admin.email, PASSWORD))
                .expectStatus()
                .isOk
                .expectHeader()
                .valueEquals(HttpHeaders.CACHE_CONTROL, "no-store, private")
                .expectBody()
                .jsonPath("$.admin.id")
                .isEqualTo(admin.id.toString())
                .jsonPath("$.admin.email")
                .isEqualTo(admin.email)
                .jsonPath("$.admin.roleCodes.length()")
                .isEqualTo(1)
                .jsonPath("$.admin.roleCodes[0]")
                .isEqualTo("SUPERADMIN")
                .returnResult()

        val setCookie = result.responseHeaders.getFirst(HttpHeaders.SET_COOKIE)!!
        val attributes = setCookie.split("; ")
        val token = attributes.first().removePrefix("${AdminSessionCookie.NAME}=")
        assertThat(AdminSessionToken.isWellFormed(token)).isTrue()
        assertThat(attributes.drop(1)).containsExactlyInAnyOrder("Path=/api/v1", "Secure", "HttpOnly", "SameSite=Lax")

        val stored = runBlocking { fixtures.sessionsOf(admin.id) }
        assertThat(stored).hasSize(1)
        val (hash, session) = stored.single()
        assertThat(hash).isEqualTo(AdminSessionToken.hashOf(token))
        assertThat(session.lastSeenAt).isAfterOrEqualTo(before.truncatedTo(java.time.temporal.ChronoUnit.MICROS))
        assertThat(session.idleExpiresAt).isEqualTo(session.lastSeenAt.plus(Duration.ofMinutes(30)))
        assertThat(session.expiresAt).isEqualTo(session.lastSeenAt.plus(Duration.ofHours(8)))
        assertThat(String(result.responseBodyContent!!)).contains("\"expiresAt\":\"${session.idleExpiresAt}\"")

        client()
            .get()
            .uri("/api/v1/me")
            .cookie(AdminSessionCookie.NAME, token)
            .exchange()
            .expectStatus()
            .isOk
            .expectBody()
            .jsonPath("$.admin.id")
            .isEqualTo(admin.id.toString())
    }

    @Test
    @DisplayName("이메일은 앞뒤 공백과 대소문자가 달라도 같은 계정으로 로그인한다")
    fun emailIsNormalized() {
        val admin = runBlocking { fixtures.createAdmin(password = PASSWORD) }

        signIn(json("  ${admin.email.uppercase()} ", PASSWORD)).expectStatus().isOk
    }

    // 계약은 정규화한 이메일을 저장하지만 고유 인덱스는 lower(email)이다. 대문자가 섞여 저장된 행도 같은 계정으로 찾는다.
    @Test
    @DisplayName("저장된 이메일에 대문자가 섞여 있어도 대소문자를 구분하지 않고 찾는다")
    fun storedEmailIsMatchedCaseInsensitively() {
        val admin = runBlocking { fixtures.createAdmin(password = PASSWORD, emailLocalPart = "Mixed.Case") }

        signIn(json(admin.email.lowercase(), PASSWORD)).expectStatus().isOk
    }

    @Test
    @DisplayName("틀린 비밀번호, 등록되지 않은 이메일, INVITED 계정은 같은 401 INVALID_CREDENTIALS이고 세션을 만들지 않는다")
    fun failuresAreIndistinguishable() {
        val admin = runBlocking { fixtures.createAdmin(password = PASSWORD) }
        val invited = runBlocking { fixtures.createAdmin(status = AdminAccountStatus.INVITED, password = PASSWORD) }

        val bodies =
            listOf(
                json(admin.email, "wrong-$PASSWORD"),
                json("nobody-${admin.id}@example.com", PASSWORD),
                json(invited.email, PASSWORD),
            ).map { body ->
                signIn(body)
                    .expectStatus()
                    .isUnauthorized
                    .expectHeader()
                    .valueEquals(HttpHeaders.CACHE_CONTROL, "no-store, private")
                    .expectHeader()
                    .doesNotExist(HttpHeaders.SET_COOKIE)
                    .expectBody()
                    .jsonPath("$.code")
                    .isEqualTo("INVALID_CREDENTIALS")
                    .returnResult()
                    .responseBodyContent!!
                    .let(::String)
                    .replace(Regex("\"requestId\":\"[^\"]+\""), "")
            }

        assertThat(bodies.toSet()).hasSize(1)
        assertThat(runBlocking { fixtures.sessionsOf(admin.id) + fixtures.sessionsOf(invited.id) }).isEmpty()
    }

    // plasurf-docs design/authentication.md "로그인 실패 제한". 관리자 기준은 CONTRACT-GAP(#23)의 제안값인 15분 5회 → 5분이다.
    @Test
    @DisplayName("같은 이메일로 5번 실패하면 맞는 비밀번호도 429 LOGIN_RATE_LIMITED와 5분의 Retry-After를 받고, 집계는 HMAC 키의 ADMIN 행이다")
    fun accountIsBlockedAfterThreshold() {
        val admin = runBlocking { fixtures.createAdmin(password = PASSWORD) }
        repeat(5) { signIn(json(admin.email, "wrong-$PASSWORD")).expectStatus().isUnauthorized }

        signIn(json(admin.email, PASSWORD))
            .expectStatus()
            .isEqualTo(429)
            .expectHeader()
            .valueEquals(HttpHeaders.RETRY_AFTER, "300")
            .expectHeader()
            .valueEquals(HttpHeaders.CACHE_CONTROL, "no-store, private")
            .expectBody()
            .jsonPath("$.code")
            .isEqualTo("LOGIN_RATE_LIMITED")

        val keys = throttleKeys.keysOf(admin.email, SourceAddress.resolve(emptyList(), clientIp))
        val rows = runBlocking { fixtures.throttleRows(keys.account) }
        assertThat(rows).singleElement().satisfies({ assertThat(it.realm).isEqualTo("ADMIN") })
        assertThat(rows.single().penaltyLevel).isEqualTo(1)
        assertThat(runBlocking { fixtures.throttleRows(admin.email.toByteArray()) }).isEmpty()
        assertThat(runBlocking { fixtures.sessionsOf(admin.id) }).isEmpty()
    }

    @Test
    @DisplayName("등록되지 않은 이메일도 같은 기준으로 집계해 6번째 시도는 429다")
    fun unknownEmailIsThrottledTheSame() {
        val email = "nobody-${UUID.randomUUID()}@example.com"
        repeat(5) { signIn(json(email, PASSWORD)).expectStatus().isUnauthorized }

        signIn(json(email, PASSWORD)).expectStatus().isEqualTo(429)
    }

    @Test
    @DisplayName("로그인에 성공하면 그 이메일의 실패 집계를 지운다")
    fun successClearsAccountCount() {
        val admin = runBlocking { fixtures.createAdmin(password = PASSWORD) }
        repeat(4) { signIn(json(admin.email, "wrong-$PASSWORD")).expectStatus().isUnauthorized }
        signIn(json(admin.email, PASSWORD)).expectStatus().isOk

        repeat(4) { signIn(json(admin.email, "wrong-$PASSWORD")).expectStatus().isUnauthorized }
        signIn(json(admin.email, PASSWORD)).expectStatus().isOk
    }

    // 같은 이메일의 시도는 잠금으로 한 줄로 서므로, 동시에 보내도 비밀번호를 확인해 401을 받는 요청은 차단 기준 횟수를 넘지 않는다.
    @Test
    @DisplayName("같은 이메일로 동시에 10번 실패해도 401은 5번을 넘지 않고 나머지는 429다")
    fun concurrentFailuresDoNotExceedThreshold() {
        val admin = runBlocking { fixtures.createAdmin(password = PASSWORD) }

        val statuses =
            runBlocking(Dispatchers.IO) {
                (1..10)
                    .map {
                        async {
                            signIn(json(admin.email, "wrong-$PASSWORD"))
                                .returnResult(String::class.java)
                                .status
                                .value()
                        }
                    }.awaitAll()
            }

        assertThat(statuses).containsOnly(401, 429)
        assertThat(statuses.count { it == 401 }).isBetween(1, 5)
        signIn(json(admin.email, PASSWORD)).expectStatus().isEqualTo(429)
    }

    // 값이 없거나, 문자열이 아니거나, 이메일 형식이 아니거나, 저장할 수 없는 문자가 있으면 입력 오류다.
    // plasurf-docs design/api/README.md "오류와 재시도", policies/product-policy.md "공통 입력 기준"
    @ParameterizedTest(name = "{0}")
    @DisplayName("입력이 계약 형식에 맞지 않으면 계정을 찾기 전에 400 VALIDATION_FAILED다")
    @ValueSource(
        strings = [
            """{"password":"long-enough-password"}""",
            """{"email":"admin@example.com"}""",
            """{"email":"   ","password":"long-enough-password"}""",
            """{"email":"not-an-email","password":"long-enough-password"}""",
            """{"email":"admin@example.com","password":"bad\u0000password"}""",
            """{"email":"admin@example.com","password":"\ud800"}""",
            """{"email":"admin@example.com","password":123}""",
            """{"email":["admin@example.com"],"password":"long-enough-password"}""",
            """{"email":"admin@example.com","password":null}""",
            """not json""",
        ],
    )
    fun invalidInputIsRejected(body: String) {
        signIn(body)
            .expectStatus()
            .isBadRequest
            .expectBody()
            .jsonPath("$.code")
            .isEqualTo("VALIDATION_FAILED")
    }

    companion object {
        private const val ALLOWED_ORIGIN = "https://admin.plasurf.com"
        private const val PASSWORD = "correct horse battery staple"
        private val random = java.security.SecureRandom()

        @JvmStatic
        @DynamicPropertySource
        fun database(registry: DynamicPropertyRegistry) = PostgresTestDatabase.registerR2dbc(registry)
    }
}
