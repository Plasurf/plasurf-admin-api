package com.plasurf.adminapi.auth.adapter.inbound.web

import com.plasurf.adminapi.auth.domain.AdminAccountStatus
import com.plasurf.adminapi.auth.domain.AdminRole
import com.plasurf.adminapi.support.AdminFixtures
import com.plasurf.adminapi.support.PostgresTestDatabase
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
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
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

// 세션 확인부터 응답까지 실제 PostgreSQL(plasurf-infra 마이그레이션 적용)로 확인한다.
// plasurf-docs design/api/admin.md "관리자 인증", design/authentication.md "관리자 인증과 접근 복구",
// infrastructure/deployment.md "쿠키와 요청 출처 검증"
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AdminSessionApiTest {
    @LocalServerPort
    private var port: Int = 0

    @Autowired
    private lateinit var database: R2dbcDatabase

    private val fixtures by lazy { AdminFixtures(database) }

    private fun client() = WebTestClient.bindToServer().baseUrl("http://localhost:$port").build()

    private fun now() = Instant.now().truncatedTo(ChronoUnit.MICROS)

    /** 로그인 10분 뒤의 일반적인 세션. */
    private fun activeSession(
        adminId: java.util.UUID,
        expiresAt: Instant = now().plus(Duration.ofHours(7)),
    ) = runBlocking {
        fixtures.createSession(
            adminId = adminId,
            lastSeenAt = now().minus(Duration.ofMinutes(10)),
            idleExpiresAt = now().plus(Duration.ofMinutes(20)),
            expiresAt = expiresAt,
        )
    }

    @Test
    @DisplayName("유효한 세션으로 내 계정을 조회하면 현재 역할만 담은 AdminSessionView를 반환하고 유휴 만료를 늦춘다")
    fun meReturnsCurrentAdminAndTouchesSession() {
        val admin = runBlocking { fixtures.createAdmin(activeRoles = setOf(AdminRole.SUPERADMIN), revokedRoles = setOf(AdminRole.OWNER)) }
        val session = activeSession(admin.id)
        val before = now()

        val body =
            client()
                .get()
                .uri("/api/v1/me")
                .cookie(AdminSessionCookie.NAME, session.token)
                .exchange()
                .expectStatus()
                .isOk
                .expectHeader()
                .valueEquals(HttpHeaders.CACHE_CONTROL, "no-store, private")
                .expectHeader()
                .exists("X-Request-Id")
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

        val stored = runBlocking { fixtures.loadSession(session.id) }
        assertThat(stored.lastSeenAt).isAfterOrEqualTo(before)
        assertThat(stored.idleExpiresAt).isEqualTo(stored.lastSeenAt.plus(Duration.ofMinutes(30)))
        assertThat(String(body.responseBodyContent!!)).contains("\"expiresAt\":\"${stored.idleExpiresAt}\"")
    }

    @Test
    @DisplayName("절대 만료가 유휴 만료보다 먼저 오면 expiresAt은 절대 만료 시각이다")
    fun expiresAtIsAbsoluteExpiryWhenEarlier() {
        val admin = runBlocking { fixtures.createAdmin() }
        val absolute = now().plus(Duration.ofMinutes(5))
        val session = activeSession(admin.id, expiresAt = absolute)

        val body =
            client()
                .get()
                .uri("/api/v1/me")
                .cookie(AdminSessionCookie.NAME, session.token)
                .exchange()
                .expectStatus()
                .isOk
                .expectBody()
                .returnResult()

        assertThat(String(body.responseBodyContent!!)).contains("\"expiresAt\":\"$absolute\"")
    }

    @Test
    @DisplayName("유휴 만료, 절대 만료, 폐기된 세션과 INVITED 계정, 저장되지 않은 토큰은 모두 401 SESSION_UNAVAILABLE이다")
    fun unusableSessionsAreRejected() {
        val admin = runBlocking { fixtures.createAdmin() }
        val invited = runBlocking { fixtures.createAdmin(status = AdminAccountStatus.INVITED) }
        val past = now().minusSeconds(1)
        val future = now().plus(Duration.ofHours(1))
        val tokens =
            runBlocking {
                listOf(
                    fixtures.createSession(admin.id, past.minusSeconds(1800), idleExpiresAt = past, expiresAt = future),
                    fixtures.createSession(admin.id, past.minusSeconds(60), idleExpiresAt = future, expiresAt = past),
                    fixtures.createSession(admin.id, past, idleExpiresAt = future, expiresAt = future, revokedAt = past),
                    fixtures.createSession(invited.id, past, idleExpiresAt = future, expiresAt = future),
                ).map { it.token } + "u".repeat(43)
            }

        tokens.forEach { token ->
            client()
                .get()
                .uri("/api/v1/me")
                .cookie(AdminSessionCookie.NAME, token)
                .exchange()
                .expectStatus()
                .isUnauthorized
                .expectBody()
                .jsonPath("$.code")
                .isEqualTo("SESSION_UNAVAILABLE")
        }
    }

    @Test
    @DisplayName("같은 이름의 세션 쿠키가 둘 이상이면 하나가 유효해도 어느 것도 쓰지 않고 401 SESSION_UNAVAILABLE이다")
    fun duplicatedSessionCookiesAreRejected() {
        val admin = runBlocking { fixtures.createAdmin() }
        val session = activeSession(admin.id)
        val before = runBlocking { fixtures.loadSession(session.id) }

        client()
            .get()
            .uri("/api/v1/me")
            .header(HttpHeaders.COOKIE, "${AdminSessionCookie.NAME}=${session.token}; ${AdminSessionCookie.NAME}=${"x".repeat(43)}")
            .exchange()
            .expectStatus()
            .isUnauthorized
            .expectBody()
            .jsonPath("$.code")
            .isEqualTo("SESSION_UNAVAILABLE")

        assertThat(runBlocking { fixtures.loadSession(session.id) }.lastSeenAt).isEqualTo(before.lastSeenAt)
    }

    // plasurf-docs design/api/README.md "오류와 재시도": 405는 METHOD_NOT_ALLOWED와 필수 Allow 헤더.
    @Test
    @DisplayName("세션이 있는 요청이 지원하지 않는 메서드로 오면 보안 필터를 지나 405 METHOD_NOT_ALLOWED와 Allow 헤더를 받는다")
    fun unsupportedMethodReturnsAllowHeader() {
        val admin = runBlocking { fixtures.createAdmin() }
        val session = activeSession(admin.id)

        val result =
            client()
                .put()
                .uri("/api/v1/me")
                .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                .cookie(AdminSessionCookie.NAME, session.token)
                .exchange()
                .expectStatus()
                .isEqualTo(405)
                .expectHeader()
                .valueEquals(HttpHeaders.CACHE_CONTROL, "no-store, private")
                .expectBody()
                .jsonPath("$.code")
                .isEqualTo("METHOD_NOT_ALLOWED")
                .returnResult()

        // /me는 계약상 GET만 지원한다. 지원하지 않는 메서드가 목록에 끼면 실패하도록 정확한 집합으로 본다.
        assertThat(result.responseHeaders.allow).containsExactly(HttpMethod.GET)
    }

    @Test
    @DisplayName("로그아웃하면 204와 같은 속성으로 쿠키를 지우고 세션을 폐기해 같은 쿠키로 다시 요청할 수 없다")
    fun signOutRevokesSessionAndClearsCookie() {
        val admin = runBlocking { fixtures.createAdmin() }
        val session = activeSession(admin.id)

        val result =
            client()
                .delete()
                .uri("/api/v1/auth/session")
                .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                .cookie(AdminSessionCookie.NAME, session.token)
                .exchange()
                .expectStatus()
                .isNoContent
                .expectHeader()
                .valueEquals(HttpHeaders.CACHE_CONTROL, "no-store, private")
                .expectBody()
                .isEmpty

        val setCookie = result.responseHeaders.getFirst(HttpHeaders.SET_COOKIE)!!
        assertThat(setCookie.split("; "))
            .contains("${AdminSessionCookie.NAME}=", "Path=/api/v1", "Max-Age=0", "Secure", "HttpOnly", "SameSite=Lax")
            .noneMatch { it.startsWith("Domain=") }
        assertThat(runBlocking { fixtures.loadSession(session.id) }.revokedAt).isNotNull()

        client()
            .get()
            .uri("/api/v1/me")
            .cookie(AdminSessionCookie.NAME, session.token)
            .exchange()
            .expectStatus()
            .isUnauthorized
    }

    @Test
    @DisplayName("유효한 세션이어도 Origin이 다르면 로그아웃을 403으로 거절하고 세션을 그대로 둔다")
    fun signOutFromOtherOriginIsForbidden() {
        val admin = runBlocking { fixtures.createAdmin() }
        val session = activeSession(admin.id)

        client()
            .delete()
            .uri("/api/v1/auth/session")
            .header(HttpHeaders.ORIGIN, "https://evil.example")
            .cookie(AdminSessionCookie.NAME, session.token)
            .exchange()
            .expectStatus()
            .isForbidden
            .expectBody()
            .jsonPath("$.code")
            .isEqualTo("FORBIDDEN")

        val stored = runBlocking { fixtures.loadSession(session.id) }
        assertThat(stored.revokedAt).isNull()
    }

    companion object {
        private const val ALLOWED_ORIGIN = "https://admin.plasurf.com"

        @JvmStatic
        @DynamicPropertySource
        fun database(registry: DynamicPropertyRegistry) = PostgresTestDatabase.registerR2dbc(registry)
    }
}
