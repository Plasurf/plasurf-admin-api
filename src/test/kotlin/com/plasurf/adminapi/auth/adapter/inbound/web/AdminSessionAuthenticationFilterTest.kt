package com.plasurf.adminapi.auth.adapter.inbound.web

import com.plasurf.adminapi.auth.application.port.inbound.AuthenticateAdminUseCase
import com.plasurf.adminapi.shared.auth.AuthenticatedAdmin
import com.plasurf.adminapi.shared.web.RequestIdFilter
import kotlinx.coroutines.delay
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.slf4j.MDC
import org.springframework.http.HttpCookie
import org.springframework.mock.http.server.reactive.MockServerHttpRequest
import org.springframework.mock.web.server.MockServerWebExchange
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatcher
import reactor.core.publisher.Mono

class AdminSessionAuthenticationFilterTest {
    // plasurf-docs infrastructure/operations.md "로그". 이 필터는 컨트롤러 밖에서 코루틴을 열어 로그 값을 직접 넘겨야 한다.
    @Test
    @DisplayName("세션을 확인하는 동안 남기는 로그에도 요청 ID가 붙는다")
    fun sessionCheckKeepsRequestIdInLogs() {
        var seen: String? = null
        val authenticate =
            object : AuthenticateAdminUseCase {
                override suspend fun authenticate(sessionToken: String): AuthenticatedAdmin? {
                    delay(1)
                    seen = MDC.get("requestId")
                    return null
                }
            }
        val filter = AdminSessionAuthenticationFilter(authenticate) { ServerWebExchangeMatcher.MatchResult.notMatch() }
        val exchange =
            MockServerWebExchange.from(MockServerHttpRequest.get("/api/v1/me").cookie(HttpCookie(AdminSessionCookie.NAME, "token")))

        RequestIdFilter().filter(exchange) { filter.filter(it) { Mono.empty() } }.block()

        assertThat(seen).isNotNull().isEqualTo(exchange.response.headers.getFirst("X-Request-Id"))
    }
}
