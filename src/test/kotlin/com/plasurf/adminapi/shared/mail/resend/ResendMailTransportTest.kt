package com.plasurf.adminapi.shared.mail.resend

import com.plasurf.adminapi.shared.mail.MailDeliveryStatus
import com.plasurf.adminapi.shared.mail.MailMessage
import com.plasurf.adminapi.shared.mail.MailPurpose
import com.plasurf.adminapi.shared.mail.TimeLimitedMailSender
import com.plasurf.adminapi.support.RecordingMailMetrics
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URI
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.time.measureTimedValue

// Resend 접수 판정. 근거: plasurf-docs design/authentication.md "이메일 확인과 발송"
@ExtendWith(OutputCaptureExtension::class)
class ResendMailTransportTest {
    private val loopback = InetAddress.getLoopbackAddress()
    private val requests = CopyOnWriteArrayList<Received>()
    private val release = CountDownLatch(1)
    private val metrics = RecordingMailMetrics()
    private var answer: (HttpExchange) -> Unit = { it.reply(200, """{"id":"49a3999c-0ce1-4ea6-ab68-afcd6dc2e794"}""") }
    private val server =
        HttpServer.create(InetSocketAddress(loopback, 0), 0).apply {
            createContext("/") { exchange ->
                requests +=
                    Received(
                        exchange.requestMethod,
                        exchange.requestURI.path,
                        exchange.requestHeaders.toMap(),
                        JsonMapper.shared().readTree(exchange.requestBody.readBytes()),
                    )
                answer(exchange)
            }
            start()
        }

    private val message = MailMessage(MailPurpose.INVITATION, "user@example.com", "초대", "본문 $LINK", "<a href=\"$LINK\">열기</a>")

    @AfterEach
    fun stop() {
        release.countDown()
        server.stop(0)
    }

    @Test
    @DisplayName("키와 발신 주소, 두 본문을 담아 한 번 보내고, 이메일 id를 받으면 접수다")
    fun sendsMail() {
        assertThat(transport().send(message)).isEqualTo(MailDeliveryStatus.ACCEPTED)

        val request = requests.single()
        assertThat(request.method).isEqualTo("POST")
        assertThat(request.path).isEqualTo("/emails")
        assertThat(request.headers["Authorization"]).containsExactly("Bearer $API_KEY")
        assertThat(request.headers["Content-type"]).containsExactly("application/json")
        // User-Agent가 없으면 Resend가 403으로 거절한다. JDK의 기본값을 쓴다.
        assertThat(request.headers["User-agent"]).isNotEmpty()
        assertThat(request.body).isEqualTo(
            JsonMapper.shared().valueToTree<JsonNode>(
                mapOf(
                    "from" to "no-reply@plasurf.com",
                    "to" to listOf(message.to),
                    "subject" to message.subject,
                    "text" to message.text,
                    "html" to message.html,
                ),
            ),
        )
    }

    @Test
    @DisplayName("HTML 본문이 없으면 html을 보내지 않는다")
    fun omitsMissingHtml() {
        transport().send(message.copy(html = null))

        assertThat(requests.single().body.has("html")).isFalse()
    }

    @Test
    @DisplayName("4xx는 한도 초과를 포함해 실패, 5xx와 리다이렉트는 접수 미확인이고, 다시 보내지 않는다")
    fun classifiesErrorStatus() {
        mapOf(
            400 to MailDeliveryStatus.FAILED,
            401 to MailDeliveryStatus.FAILED,
            403 to MailDeliveryStatus.FAILED,
            422 to MailDeliveryStatus.FAILED,
            429 to MailDeliveryStatus.FAILED,
            500 to MailDeliveryStatus.UNKNOWN,
            503 to MailDeliveryStatus.UNKNOWN,
            307 to MailDeliveryStatus.UNKNOWN,
        ).forEach { (code, expected) ->
            requests.clear()
            answer = {
                it.responseHeaders.add("Location", "/elsewhere")
                it.reply(code, """{"name":"some_error","message":"거절"}""")
            }

            assertThat(transport().send(message)).`as`("$code").isEqualTo(expected)
            assertThat(requests).`as`("$code").hasSize(1)
        }
    }

    // plasurf-docs infrastructure/operations.md "앱에서 보내는 지표"의 Resend 오류 코드 표
    @Test
    @DisplayName("429의 오류 코드가 한도 초과면 종류별로 한 번 세고, 다른 코드·읽지 못한 본문·429가 아닌 응답은 세지 않는다")
    fun countsProviderLimits() {
        val ignored = listOf("""{"name":"some_error"}""", """{"name":1}""", """["rate_limit_exceeded"]""", "not json", "")
        ignored.forEach { body ->
            answer = { it.reply(429, body) }
            assertThat(transport().send(message)).`as`(body).isEqualTo(MailDeliveryStatus.FAILED)
        }
        answer = { it.reply(403, """{"name":"daily_quota_exceeded"}""") }
        transport().send(message)

        mapOf("rate_limit_exceeded" to "REQUEST_RATE", "daily_quota_exceeded" to "DAILY_QUOTA", "monthly_quota_exceeded" to "MONTHLY_QUOTA")
            .forEach { (code, limit) ->
                metrics.counted.clear()
                answer = { it.reply(429, """{"statusCode":429,"name":"$code","message":"거절"}""") }

                assertThat(transport().send(message)).`as`(code).isEqualTo(MailDeliveryStatus.FAILED)
                await().atMost(Duration.ofSeconds(10)).untilAsserted {
                    assertThat(metrics.counted).containsExactly("providerLimit INVITATION $limit")
                }
            }
    }

    // 판정은 본문을 기다리지 않는다. 멈춘 본문을 끊지 않으면 연결과 스레드가 쌓인다.
    @Test
    @DisplayName("429의 본문이 멈추면 읽기를 끊어 연결을 닫고 한도 초과로 세지 않는다")
    fun stalledLimitBodyIsCutOff() {
        ServerSocket(0, 1, loopback).use { socket ->
            val clientClosed = CountDownLatch(1)
            thread(isDaemon = true) {
                socket.accept().use {
                    it.getInputStream().read(ByteArray(64 * 1024))
                    it.getOutputStream().write(
                        "HTTP/1.1 429 X\r\nContent-Length: 100\r\n\r\n{\"name\":\"rate_limit_exceeded\"".toByteArray(),
                    )
                    it.getOutputStream().flush()
                    runCatching { it.getInputStream().readAllBytes() }
                    clientClosed.countDown()
                }
            }

            assertThat(transport(socket.localPort).send(message)).isEqualTo(MailDeliveryStatus.FAILED)
            assertThat(clientClosed.await(10, TimeUnit.SECONDS)).isTrue()
            assertThat(metrics.counted).isEmpty()
        }
    }

    @Test
    @DisplayName("성공 응답이어도 이메일 id를 읽지 못하면 접수 미확인이다")
    fun successWithoutIdIsUnknown() {
        listOf("", "{}", "[]", "not json", """{"id":null}""", """{"id":""}""", """{"id":1}""").forEach { body ->
            answer = { it.reply(200, body) }

            assertThat(transport().send(message)).`as`(body).isEqualTo(MailDeliveryStatus.UNKNOWN)
        }
    }

    @Test
    @DisplayName("본문이 끊기거나 오지 않아도 4xx는 실패로 확정하고, 성공 응답은 접수 미확인이다")
    fun classifiesIncompleteBody() {
        listOf(
            Triple(429, true, MailDeliveryStatus.FAILED),
            Triple(429, false, MailDeliveryStatus.FAILED),
            Triple(200, true, MailDeliveryStatus.UNKNOWN),
        ).forEach { (code, disconnect, expected) ->
            ServerSocket(0, 1, loopback).use { socket ->
                val finished = CountDownLatch(1)
                thread(isDaemon = true) {
                    runCatching {
                        socket.accept().use {
                            it.getInputStream().read(ByteArray(64 * 1024))
                            it.getOutputStream().write("HTTP/1.1 $code X\r\nContent-Length: 100\r\n\r\n{\"id\":".toByteArray())
                            it.getOutputStream().flush()
                            // 끊지 않는 경우에는 판정이 끝날 때까지 본문을 마저 보내지 않고 기다린다.
                            if (!disconnect) finished.await(10, TimeUnit.SECONDS)
                        }
                    }
                }

                val (status, took) = measureTimedValue { transport(socket.localPort).send(message) }
                finished.countDown()

                assertThat(status).`as`("$code disconnect=$disconnect").isEqualTo(expected)
                assertThat(took.inWholeMilliseconds).`as`("$code disconnect=$disconnect").isLessThan(4_000)
            }
        }
    }

    // 요청 제한 시간은 헤더까지만 적용된다. 본문이 멈추면 TimeLimitedMailSender가 끊어야 한다.
    @Test
    @DisplayName("성공 응답의 본문이 끊기지 않고 멈추면 제한 시간에 접수 미확인으로 끝내고 연결을 닫는다")
    fun stalledSuccessBodyIsCutOff() {
        ServerSocket(0, 1, loopback).use { socket ->
            val clientClosed = CountDownLatch(1)
            thread(isDaemon = true) {
                socket.accept().use {
                    it.getInputStream().read(ByteArray(64 * 1024))
                    it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 100\r\n\r\n{\"id\":".toByteArray())
                    it.getOutputStream().flush()
                    // 요청이 나뉘어 와도 남은 바이트를 종료로 보지 않게, 연결이 끝나거나(EOF) 재설정될 때까지 읽는다.
                    runCatching { it.getInputStream().readAllBytes() }
                    clientClosed.countDown()
                }
            }
            val sender = TimeLimitedMailSender(transport(socket.localPort), Duration.ofMillis(500), metrics)

            val (status, took) = measureTimedValue { runBlocking { sender.send(message) } }

            assertThat(status).isEqualTo(MailDeliveryStatus.UNKNOWN)
            assertThat(took.inWholeMilliseconds).isLessThan(3_000)
            assertThat(clientClosed.await(3, TimeUnit.SECONDS)).isTrue()
        }
    }

    @Test
    @DisplayName("연결하지 못하면 실패다")
    fun connectionRefusedIsFailed() {
        val closedPort = ServerSocket(0, 1, loopback).use { it.localPort }

        assertThat(transport(closedPort).send(message)).isEqualTo(MailDeliveryStatus.FAILED)
    }

    @Test
    @DisplayName("요청을 넘긴 뒤 답 없이 끊기면 접수 미확인이고, 다시 보내지 않는다")
    fun droppedResponseIsUnknown() {
        val connections = AtomicInteger()
        ServerSocket(0, 5, loopback).use { socket ->
            thread(isDaemon = true) {
                runCatching {
                    while (true) {
                        socket.accept().use {
                            connections.incrementAndGet()
                            it.getInputStream().read(ByteArray(64 * 1024))
                        }
                    }
                }
            }

            assertThat(transport(socket.localPort).send(message)).isEqualTo(MailDeliveryStatus.UNKNOWN)
            assertThat(connections).hasValue(1)
        }
    }

    @Test
    @DisplayName("제한 시간 안에 답이 없으면 접수 미확인이다")
    fun slowResponseIsUnknown() {
        answer = { release.await(10, TimeUnit.SECONDS) }

        assertThat(transport(timeout = Duration.ofMillis(300)).send(message)).isEqualTo(MailDeliveryStatus.UNKNOWN)
    }

    @Test
    @DisplayName("로그에는 상태 코드만 남기고, 받는 주소·링크·키·오류 응답의 내용은 남기지 않는다")
    fun logsNoPersonalData(output: CapturedOutput) {
        listOf(403, 429).forEach { code ->
            answer = { it.reply(code, """{"name":"validation_error","message":"only to ${message.to}"}""") }
            transport().send(message)
        }

        assertThat(output.all).contains("status=FAILED, http=403", "status=FAILED, http=429")
        assertThat(output.all).doesNotContain(message.to, LINK, API_KEY, "validation_error", "only to")
    }

    private fun transport(
        port: Int = server.address.port,
        timeout: Duration = Duration.ofSeconds(5),
    ) = ResendMailTransport(
        API_KEY,
        "no-reply@plasurf.com",
        timeout,
        metrics,
        URI.create("http://${loopback.hostAddress}:$port/emails"),
    )

    private fun HttpExchange.reply(
        status: Int,
        body: String,
    ) = use {
        val bytes = body.toByteArray()
        sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        if (bytes.isNotEmpty()) responseBody.write(bytes)
    }

    private data class Received(
        val method: String,
        val path: String,
        val headers: Map<String, List<String>>,
        val body: JsonNode,
    )

    private companion object {
        const val API_KEY = "test-only-key"
        const val LINK = "https://admin.example.com/invitation#token=secret"
    }
}
