package com.plasurf.adminapi.shared.metrics.google

import com.plasurf.adminapi.shared.google.metadata.MetadataAccessToken
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.micrometer.registry.otlp.OtlpMetricsSender
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertTimeoutPreemptively
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

// 근거: plasurf-docs infrastructure/operations.md "앱에서 보내는 지표"(다시 보내지 않는다), "로그"
@ExtendWith(OutputCaptureExtension::class)
class GoogleMetricsSenderTest {
    private val calls = CopyOnWriteArrayList<String>()
    private var answerToken: (HttpExchange) -> Unit = { it.reply(200, """{"access_token":"$TOKEN"}""".toByteArray()) }
    private var answerExport: (HttpExchange) -> Unit = { it.reply(200) }

    // 응답을 보류한 처리기를 테스트가 끝날 때 풀어 준다.
    private val release = CountDownLatch(1)
    private val executor = Executors.newVirtualThreadPerTaskExecutor()
    private val server =
        HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
            createContext("/computeMetadata/") {
                calls += "token"
                answerToken(it)
            }
            createContext("/v1/metrics") {
                val headers = it.requestHeaders
                calls += "${it.requestMethod} ${headers.getFirst("Content-Type")} ${headers.getFirst("Authorization")} " +
                    it.requestBody.readBytes().toList()
                answerExport(it)
            }
            executor = this@GoogleMetricsSenderTest.executor
            start()
        }
    private val address = "http://${server.address.address.hostAddress}:${server.address.port}"

    @AfterEach
    fun stop() {
        release.countDown()
        server.stop(0)
        executor.close()
    }

    private fun send(
        timeout: Duration = Duration.ofSeconds(10),
        to: String = "$address/v1/metrics",
    ) {
        val http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()
        GoogleMetricsSender(http, MetadataAccessToken(http, URI.create(address)), timeout, "$address/v1/metrics")
            .send(
                OtlpMetricsSender.Request
                    .builder(byteArrayOf(10, 1, 2))
                    .address(to)
                    .headers(emptyMap())
                    .build(),
            )
    }

    @Test
    @DisplayName("보낼 때마다 실행 계정의 토큰을 새로 받아 본문을 그대로 보내고, 받아들이면 로그를 남기지 않는다")
    fun sendsWithFreshToken(output: CapturedOutput) {
        send()
        // 거절한 값이 없는 응답은 빈 partial_success로도 온다.
        answerExport = { it.reply(200, byteArrayOf(10, 0)) }
        send()

        val export = "POST application/x-protobuf Bearer $TOKEN [10, 1, 2]"
        assertThat(calls).containsExactly("token", export, "token", export)
        assertThat(output.all).doesNotContain(WARNING)
    }

    // https://opentelemetry.io/docs/specs/otlp/ "Partial Success"
    @Test
    @DisplayName("모두 받아들이고 경고 문구만 보낸 응답은 실패로 남기지 않는다")
    fun warningOnlyResponseIsAccepted(output: CapturedOutput) {
        listOf(partialSuccess(rejected = null), partialSuccess(rejected = 0)).forEach { body ->
            answerExport = { it.reply(200, body) }
            send()
        }

        assertThat(calls).hasSize(4)
        assertThat(output.all).doesNotContain(WARNING, LEAK)
    }

    @Test
    @DisplayName("거절, 일부 거절, 해석할 수 없는 응답, 토큰 거절은 예외 없이 이유만 한 줄 남기고, 다시 보내지 않으며 토큰과 응답 본문을 남기지 않는다")
    fun logsReasonOnly(output: CapturedOutput) {
        answerExport = { it.reply(500, LEAK.toByteArray()) }
        send()
        listOf(partialSuccess(rejected = 1), partialSuccess(rejected = 300), LEAK.toByteArray()).forEach { body ->
            answerExport = { it.reply(200, body) }
            send()
        }
        assertThat(calls).hasSize(8)
        answerToken = { it.reply(403, LEAK.toByteArray()) }
        send()

        assertThat(calls).hasSize(9)
        assertThat(
            output.all
                .lines()
                .filter { WARNING in it }
                .map { it.substringAfter("reason=") },
        ).containsExactly("HTTP_500", "PARTIALLY_REJECTED(1)", "PARTIALLY_REJECTED(300)", "UNREADABLE_RESPONSE", "TOKEN_REJECTED")
        assertThat(output.all).doesNotContain(LEAK, TOKEN, "\tat ")
    }

    @Test
    @DisplayName("토큰이나 전송의 응답이 오지 않아도 제한 시간에 끝낸다")
    fun stopsWaiting(output: CapturedOutput) {
        val held: (HttpExchange) -> Unit = {
            release.await()
            it.close()
        }
        assertTimeoutPreemptively(Duration.ofSeconds(20)) {
            answerExport = held
            send(Duration.ofMillis(500))
            answerToken = held
            send(Duration.ofMillis(500))
        }

        assertThat(output.all.lines().filter { WARNING in it }).hasSize(2).allMatch { "reason=TIMEOUT" in it }
    }

    @Test
    @DisplayName("연결하지 못하거나 정한 주소가 아니면 예외 없이 종류만 남기고, 다른 주소에는 토큰을 받지도 보내지도 않는다")
    fun failsQuietly(output: CapturedOutput) {
        send(to = "$address/elsewhere")
        assertThat(calls).isEmpty()
        server.stop(0)
        send()

        assertThat(output.all).contains("reason=UNEXPECTED_ADDRESS", "reason=ConnectException").doesNotContain("\tat ")
    }

    /** 경고 문구 [LEAK]와 거절 건수를 담은 `ExportMetricsServiceResponse`. 건수가 `null`이면 필드를 넣지 않는다. */
    private fun partialSuccess(rejected: Int?): ByteArray {
        val message = LEAK.toByteArray()
        // 1번 필드(varint, 두 바이트로 적는다)와 2번 필드(문자열)
        val count = rejected?.let { byteArrayOf(8, ((it and 0x7f) or 0x80).toByte(), (it shr 7).toByte()) } ?: ByteArray(0)
        val partial = count + byteArrayOf(18, message.size.toByte()) + message
        return byteArrayOf(10, partial.size.toByte()) + partial
    }

    private fun HttpExchange.reply(
        status: Int,
        body: ByteArray = ByteArray(0),
    ) = use {
        sendResponseHeaders(status, if (body.isEmpty()) -1 else body.size.toLong())
        if (body.isNotEmpty()) responseBody.write(body)
    }

    private companion object {
        const val TOKEN = "test-only-token"
        const val LEAK = "secret-response-body"
        const val WARNING = "지표를 보내지 못했다"
    }
}
