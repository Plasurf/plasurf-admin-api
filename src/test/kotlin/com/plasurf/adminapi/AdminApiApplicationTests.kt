package com.plasurf.adminapi

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.ApplicationContext
import org.springframework.http.HttpHeaders
import org.springframework.mail.javamail.JavaMailSenderImpl
import org.springframework.security.core.userdetails.ReactiveUserDetailsService
import org.springframework.test.web.reactive.server.WebTestClient

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AdminApiApplicationTests {
    @LocalServerPort
    private var port: Int = 0

    @Autowired
    private lateinit var context: ApplicationContext

    private fun client() = WebTestClient.bindToServer().baseUrl("http://localhost:$port").build()

    // Spring Boot는 기본 사용자를 만들 때 비밀번호를 생성해 시작 로그에 남긴다. 이 앱은 세션 쿠키로만 인증하므로 만들지 않는다.
    @Test
    @DisplayName("Spring의 기본 사용자를 만들지 않아, 자동 생성한 비밀번호가 로그에 남지 않는다")
    fun hasNoDefaultUser(
        @Autowired users: ObjectProvider<ReactiveUserDetailsService>,
    ) {
        assertThat(users.toList()).isEmpty()
    }

    @Test
    @DisplayName("liveness 상태 확인은 인증 없이 열리고, 클라이언트 값 대신 서버가 발급한 X-Request-Id를 반환한다")
    fun livenessIsPublicWithServerRequestId() {
        client()
            .get()
            .uri("/actuator/health/liveness")
            .header("X-Request-Id", "untrusted-client-id")
            .exchange()
            .expectStatus()
            .isOk
            .expectHeader()
            .exists("X-Request-Id")
            .expectHeader()
            .valueMatches("X-Request-Id", "[0-9a-f-]{36}")
    }

    // 지표는 밖으로 보내기만 한다. plasurf-docs infrastructure/operations.md "앱에서 보내는 지표"
    @Test
    @DisplayName("지표 조회 경로는 열지 않는다")
    fun metricsEndpointIsNotExposed() {
        assertThat(context.containsBean("metricsEndpoint")).isFalse()
        client()
            .get()
            .uri("/actuator/metrics")
            .exchange()
            .expectStatus()
            .isUnauthorized
    }

    // 메일 서버 장애는 발송 결과(FAILED·UNKNOWN)로 다루고 앱 상태에 넣지 않는다. 메일 상태 검사가 켜져 있으면 SMTP 서버에 닿지 못할 때
    // 전체 상태가 DOWN이 된다. SMTP 서버 주소가 비어 있어도(테스트 설정) Spring Boot는 메일 클라이언트를 만들어 검사가 켜질 수 있다.
    @Test
    @DisplayName("메일 클라이언트가 있어도 메일 서버 상태 검사는 앱 상태에 넣지 않는다")
    fun mailServerIsNotPartOfHealth() {
        assertThat(context.getBeanNamesForType(JavaMailSenderImpl::class.java)).isNotEmpty()
        assertThat(context.containsBean("mailHealthContributor")).isFalse()
    }

    // Contract: plasurf-docs design/api/admin.md "관리자 세션 응답 형식"
    @Test
    @DisplayName("관리자 세션 없이 업무 API를 요청하면 401 SESSION_UNAVAILABLE 오류 본문과 같은 requestId의 X-Request-Id를 반환한다")
    fun adminEndpointsWithoutSessionReturnSessionUnavailable() {
        val result =
            client()
                .get()
                .uri("/api/v1/me")
                .exchange()
                .expectStatus()
                .isUnauthorized
                .expectHeader()
                .contentType("application/json")
                .expectHeader()
                .valueMatches("Cache-Control", ".*no-store.*")
                .expectBody()
                .jsonPath("$.code")
                .isEqualTo("SESSION_UNAVAILABLE")
                .returnResult()
        val requestId = result.responseHeaders.getFirst("X-Request-Id")
        assertThat(requestId).matches("[0-9a-f-]{36}")
        assertThat(String(result.responseBodyContent!!)).contains("\"requestId\":\"$requestId\"")
    }

    // 아래는 DB 없이 확인할 수 있는 요청 출처·세션 규칙이다. 유효한 세션과 함께 확인하는 것은 AdminSessionApiTest에 있다.
    // plasurf-docs infrastructure/deployment.md "쿠키와 요청 출처 검증"
    @ParameterizedTest(name = "Origin: {0}")
    @DisplayName("상태 변경 요청의 Origin이 없거나 허용 출처와 스킴·호스트·포트·형식 중 하나라도 다르면 403 FORBIDDEN이다")
    @ValueSource(
        strings = [
            "",
            "https://evil.example",
            "http://admin.plasurf.com",
            "https://admin.plasurf.com:8443",
            "https://admin.plasurf.com/",
            "https://ADMIN.plasurf.com",
            "null",
        ],
    )
    fun stateChangeFromOtherOriginIsForbidden(origin: String) {
        client()
            .delete()
            .uri("/api/v1/auth/session")
            .headers { headers -> if (origin.isNotEmpty()) headers.set(HttpHeaders.ORIGIN, origin) }
            .exchange()
            .expectStatus()
            .isForbidden
            .expectHeader()
            .valueEquals(HttpHeaders.CACHE_CONTROL, "no-store, private")
            .expectBody()
            .jsonPath("$.code")
            .isEqualTo("FORBIDDEN")
            .jsonPath("$.requestId")
            .exists()
    }

    @Test
    @DisplayName("Origin 헤더가 두 개면 하나가 허용 출처여도 403 FORBIDDEN이다")
    fun duplicatedOriginHeaderIsForbidden() {
        client()
            .delete()
            .uri("/api/v1/auth/session")
            .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN, "https://evil.example")
            .exchange()
            .expectStatus()
            .isForbidden
    }

    // plasurf-docs design/api/admin.md "관리자 세션 응답 형식"
    @Test
    @DisplayName("Origin이 맞아도 세션이 없거나 형식이 틀린 쿠키면 상태 변경 요청은 401 SESSION_UNAVAILABLE이다")
    fun stateChangeWithAllowedOriginButNoSessionIsUnauthorized() {
        client()
            .post()
            .uri("/api/v1/admin-invitations")
            .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
            .bodyValue(mapOf("email" to "a@example.com"))
            .exchange()
            .expectStatus()
            .isUnauthorized
            .expectBody()
            .jsonPath("$.code")
            .isEqualTo("SESSION_UNAVAILABLE")

        client()
            .delete()
            .uri("/api/v1/auth/session")
            .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
            .cookie("plasurf_admin_session", "not-a-session-token")
            .exchange()
            .expectStatus()
            .isUnauthorized
    }

    // 로그인은 세션 없이 열지만 Origin은 확인한다. 일회용 링크 경로는 쿠키를 쓰지 않아 Origin을 확인하지 않는다.
    // 아직 이 경로들의 핸들러가 없어 405·404가 되지만, 보안 필터가 401·403으로 막지 않는지만 본다.
    @Test
    @DisplayName("로그인은 Origin만 확인하고, 일회용 링크 경로는 세션과 Origin 없이 보안 필터를 통과한다")
    fun sessionlessEndpointsPassSecurityFilters() {
        client()
            .post()
            .uri("/api/v1/auth/session")
            .bodyValue(mapOf("email" to "a@example.com"))
            .exchange()
            .expectStatus()
            .isForbidden

        client()
            .post()
            .uri("/api/v1/auth/session")
            .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
            .bodyValue(mapOf("email" to "a@example.com"))
            .exchange()
            .expectStatus()
            .value { status -> assertThat(status).isNotIn(401, 403) }

        listOf("link-validations", "invitation-acceptances", "password-reset-requests", "password-resets").forEach { path ->
            client()
                .post()
                .uri("/api/v1/auth/$path")
                .bodyValue(mapOf("token" to "t"))
                .exchange()
                .expectStatus()
                .value { status -> assertThat(status).isNotIn(401, 403) }
        }
    }

    private companion object {
        const val ALLOWED_ORIGIN = "https://admin.plasurf.com"
    }
}
