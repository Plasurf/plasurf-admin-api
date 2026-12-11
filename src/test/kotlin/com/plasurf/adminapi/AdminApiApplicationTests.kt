package com.plasurf.adminapi

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.test.web.reactive.server.WebTestClient

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AdminApiApplicationTests {
    @LocalServerPort
    private var port: Int = 0

    private fun client() = WebTestClient.bindToServer().baseUrl("http://localhost:$port").build()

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

    // Spring Security's default CSRF filter runs before the session check, so a state change without a session is
    // rejected with 403 instead of the contract's 401 SESSION_UNAVAILABLE. Admin authentication replaces CSRF with the
    // Origin check (plasurf-docs infrastructure/deployment.md "쿠키와 요청 출처 검증"); update this test then.
    @Test
    @DisplayName("세션 없이 상태 변경을 요청하면 지금은 CSRF 필터가 먼저 거절해 403 FORBIDDEN 오류 본문을 반환한다")
    fun stateChangeWithoutSessionIsRejectedByCsrfFirst() {
        client()
            .post()
            .uri("/api/v1/admin-invitations")
            .bodyValue(mapOf("email" to "a@example.com"))
            .exchange()
            .expectStatus()
            .isForbidden
            .expectHeader()
            .exists("X-Request-Id")
            .expectBody()
            .jsonPath("$.code")
            .isEqualTo("FORBIDDEN")
            .jsonPath("$.requestId")
            .exists()
    }
}
