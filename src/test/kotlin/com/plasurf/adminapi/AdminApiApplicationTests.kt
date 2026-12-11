package com.plasurf.adminapi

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

    @Test
    @DisplayName("관리자 인증을 구현하기 전에는 업무 API 요청을 막고 X-Request-Id를 반환한다")
    fun adminEndpointsAreClosedUntilAuthentication() {
        client()
            .get()
            .uri("/api/v1/me")
            .exchange()
            .expectStatus()
            .is4xxClientError
            .expectHeader()
            .exists("X-Request-Id")
    }
}
