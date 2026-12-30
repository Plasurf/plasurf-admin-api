package com.plasurf.adminapi.shared.web

import ch.qos.logback.classic.spi.ILoggingEvent
import com.plasurf.adminapi.shared.error.web.ApiErrorHandler
import com.plasurf.adminapi.shared.error.web.ErrorResponseWriter
import com.plasurf.adminapi.support.LogEvents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.reactor.mono
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.test.web.reactive.server.WebTestClient
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.reactive.config.EnableWebFlux
import org.springframework.web.server.WebFilter
import tools.jackson.databind.json.JsonMapper

// plasurf-docs infrastructure/operations.md "로그", design/api/README.md "오류와 재시도": 로그의 요청 ID는 X-Request-Id와 같다.
class RequestLogContextTest {
    private val spring = AnnotationConfigApplicationContext(TestApp::class.java)
    private val client = WebTestClient.bindToApplicationContext(spring).build()
    private val logs = LogEvents(LOGGER)
    private val errorLogs = LogEvents(ApiErrorHandler::class.java.name)

    @AfterEach
    fun close() {
        logs.close()
        errorLogs.close()
        spring.close()
    }

    @Test
    @DisplayName("동시에 처리한 요청마다 스레드를 옮겨도 자기 X-Request-Id가 로그에 붙고 서로 섞이지 않는다")
    fun keepsEachRequestsOwnId() {
        val requestIds =
            runBlocking(Dispatchers.IO) {
                (1..50).map { n -> async { "$n" to requestId("/work/$n") } }.awaitAll().toMap()
            }

        assertThat(requestIds.values).doesNotHaveDuplicates()
        // 요청마다 보안 필터, 컨트롤러 시작, 스레드를 옮긴 뒤, 돌아온 뒤 네 번 남긴다.
        val seen = logs.all.groupBy({ it.formattedMessage.substringAfterLast(' ') }, { it.requestId })
        assertThat(seen).isEqualTo(requestIds.mapValues { (_, id) -> List(4) { id } })
    }

    @Test
    @DisplayName("요청이 끝나면 처리한 스레드에 값이 남지 않는다")
    fun leavesNothingOnTheThread() {
        requestId("/work/1")

        assertThat(MDC.getCopyOfContextMap().orEmpty()).isEmpty()
    }

    @Test
    @DisplayName("서버 오류 로그의 요청 ID는 응답 헤더·본문과 같고 예외가 같은 로그에 있다")
    fun serverErrorLogCarriesRequestId() {
        val response =
            client
                .get()
                .uri("/fail")
                .header("traceparent", "00-$TRACE_ID-00f067aa0ba902b7-01")
                .exchange()
                .expectStatus()
                .is5xxServerError
                .expectBody()
                .returnResult()

        val event = errorLogs.all.single()
        val requestId = response.responseHeaders.getFirst("X-Request-Id")
        assertThat(event.requestId).isNotNull().isEqualTo(requestId)
        assertThat(String(response.responseBodyContent!!)).contains("\"requestId\":\"$requestId\"")
        assertThat(event.mdcPropertyMap["traceId"]).isEqualTo(TRACE_ID)
        assertThat(event.throwableProxy.message).isEqualTo("실패")
        assertThat(MDC.getCopyOfContextMap().orEmpty()).isEmpty()
    }

    @Test
    @DisplayName("traceparent의 추적 ID를 로그에 붙인다")
    fun readsTraceId() {
        requestId("/work/1", "00-$TRACE_ID-00f067aa0ba902b7-01")

        assertThat(logs.all.map { it.mdcPropertyMap["traceId"] }).hasSize(4).containsOnly(TRACE_ID)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "secret-value",
            "00-0AF7651916CD43DD8448EB211C80319C-00f067aa0ba902b7-01",
            "00-00000000000000000000000000000000-00f067aa0ba902b7-01",
            "00-0af7651916cd43dd8448eb211c80319c-0000000000000000-01",
            "00-0af7651916cd43dd8448eb211c80319c-00f067aa0ba902b7-01-extra",
        ],
    )
    @DisplayName("형식이 틀린 traceparent는 로그에 붙이지 않는다")
    fun ignoresMalformedTraceparent(traceparent: String) {
        requestId("/work/1", traceparent)

        assertThat(logs.all).hasSize(4).allSatisfy { assertThat(it.mdcPropertyMap).containsOnlyKeys("requestId") }
    }

    private fun requestId(
        uri: String,
        traceparent: String? = null,
    ): String =
        client
            .get()
            .uri(uri)
            .headers { headers -> traceparent?.let { headers.set("traceparent", it) } }
            .exchange()
            .expectStatus()
            .isOk
            .expectBody()
            .returnResult()
            .responseHeaders
            .getFirst("X-Request-Id")!!

    private val ILoggingEvent.requestId: String? get() = mdcPropertyMap["requestId"]

    @Configuration
    @EnableWebFlux
    class TestApp {
        @Bean
        fun requestIdFilter() = RequestIdFilter()

        /** 세션 확인 필터처럼 컨트롤러 밖에서 코루틴을 연다. */
        @Bean
        fun coroutineFilter() =
            WebFilter { exchange, chain ->
                mono(exchange.requestLogContext()) {
                    delay(1)
                    if (exchange.request.path.value() != "/fail") {
                        log.info(
                            "필터 {}",
                            exchange.request.path
                                .value()
                                .substringAfterLast('/'),
                        )
                    }
                }.then(chain.filter(exchange))
            }

        @Bean
        fun errorHandler() = ApiErrorHandler(ErrorResponseWriter(JsonMapper.builder().build()))

        @Bean
        fun controller() = TestController()
    }

    @RestController
    class TestController {
        @GetMapping("/work/{n}")
        suspend fun work(
            @PathVariable n: String,
        ): String {
            log.info("시작 {}", n)
            withContext(Dispatchers.Default) {
                delay(5)
                log.info("다른 스레드 {}", n)
            }
            delay(5)
            log.info("돌아옴 {}", n)
            return n
        }

        @GetMapping("/fail")
        suspend fun fail(): String {
            delay(1)
            error("실패")
        }
    }

    private companion object {
        const val LOGGER = "com.plasurf.test.request-log"
        const val TRACE_ID = "0af7651916cd43dd8448eb211c80319c"
        val log = LoggerFactory.getLogger(LOGGER)
    }
}
