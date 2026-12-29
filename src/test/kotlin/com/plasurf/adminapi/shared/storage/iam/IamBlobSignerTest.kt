package com.plasurf.adminapi.shared.storage.iam

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertTimeoutPreemptively
import tools.jackson.databind.json.JsonMapper
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpTimeoutException
import java.time.Duration
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

// 메타데이터 서버와 IAM Service Account Credentials API의 응답 모양은 Google Cloud 문서를 따른다. 실제 Google API는 부르지 않는다.
class IamBlobSignerTest {
    private val loopback = InetAddress.getLoopbackAddress()
    private val calls = CopyOnWriteArrayList<String>()
    private var answerToken: (HttpExchange) -> Unit = { it.reply("""{"access_token":"$TOKEN","expires_in":3599,"token_type":"Bearer"}""") }
    private var answerSign: (HttpExchange) -> Unit = { it.reply("""{"keyId":"1","signedBlob":"${base64(SIGNATURE)}"}""") }

    // 응답을 보류한 처리기를 테스트가 끝날 때 풀어 준다.
    private val release = CountDownLatch(1)
    private val executor = Executors.newVirtualThreadPerTaskExecutor()
    private val server =
        HttpServer.create(InetSocketAddress(loopback, 0), 0).apply {
            createContext("/computeMetadata/") {
                calls += "${it.requestMethod} ${it.requestURI} ${it.requestHeaders.getFirst("Metadata-Flavor")}"
                answerToken(it)
            }
            createContext("/v1/") {
                val payload = JsonMapper.shared().readTree(it.requestBody.readBytes())["payload"].asString()
                calls += "${it.requestMethod} ${it.requestURI} ${it.requestHeaders.getFirst("Authorization")} " +
                    Base64.getDecoder().decode(payload).decodeToString()
                answerSign(it)
            }
            executor = this@IamBlobSignerTest.executor
            start()
        }

    @AfterEach
    fun stop() {
        release.countDown()
        server.stop(0)
        executor.close()
    }

    private fun sign(timeout: Duration = Duration.ofSeconds(10)): ByteArray {
        val address = URI.create("http://${loopback.hostAddress}:${server.address.port}")
        return runBlocking { IamBlobSigner(ACCOUNT, timeout, metadata = address, credentials = address).sign(PAYLOAD.toByteArray()) }
    }

    @Test
    @DisplayName("실행 계정의 토큰으로 서명 계정의 signBlob을 불러 서명을 받는다")
    fun signsWithAccount() {
        assertThat(sign()).isEqualTo(SIGNATURE)

        assertThat(calls).containsExactly(
            "GET /computeMetadata/v1/instance/service-accounts/default/token Google",
            "POST /v1/projects/-/serviceAccounts/$ACCOUNT:signBlob Bearer $TOKEN $PAYLOAD",
        )
    }

    @Test
    @DisplayName("거절, 리다이렉트, 해석할 수 없는 응답, 끊긴 연결이면 실패하고, 토큰과 서명할 내용, 응답 본문을 예외에 남기지 않는다")
    fun failsWithoutLeaking() {
        val answers =
            listOf<(HttpExchange) -> Unit>(
                { it.reply("""{"error":{"message":"$LEAK"}}""", status = 403) },
                {
                    it.responseHeaders.add("Location", it.requestURI.toString())
                    it.reply("", status = 302)
                },
                { it.reply("$LEAK {") },
                { it.reply("""{"other":"$LEAK"}""") },
                // 헤더에 넣을 수 없는 토큰
                { it.reply("""{"access_token":"$TOKEN\n$LEAK"}""") },
                { it.close() },
            )
        val signed = answerSign
        val issued = answerToken
        answers.forEachIndexed { index, answer ->
            answerToken = issued
            answerSign = answer
            assertSafeFailure("서명 $index")
            answerToken = answer
            answerSign = signed
            assertSafeFailure("토큰 $index")
        }
    }

    @Test
    @DisplayName("토큰 발급과 서명을 합쳐 제한 시간까지만 기다리고, 요청 취소가 아니라 일반 오류로 실패한다")
    fun limitsWaiting() {
        // 각각은 제한 시간 안에 끝나고 합치면 넘는다. 단계마다 따로 기다리면 성공한다. CI가 느려도 서명은 시작하도록 토큰은 일찍 준다.
        val (issue, reply) = answerToken to answerSign
        answerToken = {
            Thread.sleep(500)
            issue(it)
        }
        answerSign = {
            Thread.sleep(1_700)
            reply(it)
        }

        val failure = runCatching { sign(Duration.ofSeconds(2)) }.exceptionOrNull()

        assertThat(failure).isInstanceOf(IllegalStateException::class.java).isNotInstanceOf(CancellationException::class.java)
        assertThat(calls).hasSize(2)
    }

    @Test
    @DisplayName("서명 API가 응답하지 않으면 응답을 기다리지 않고 제한 시간에 실패한다")
    fun failsWhileResponseIsHeld() {
        answerSign = {
            release.await()
            it.close()
        }

        val failure =
            assertTimeoutPreemptively(Duration.ofSeconds(20)) { runCatching { sign(Duration.ofSeconds(2)) }.exceptionOrNull() }

        // 전체 제한 시간과 HTTP 요청의 제한 시간이 거의 함께 끝나 어느 쪽 예외든 나올 수 있다. 다른 이유의 실패는 받지 않는다.
        assertThat(failure).isNotInstanceOf(CancellationException::class.java).satisfiesAnyOf(
            { assertThat(it).isInstanceOf(HttpTimeoutException::class.java) },
            { assertThat(it).isInstanceOf(IllegalStateException::class.java).hasMessageContaining("제한 시간") },
        )
        assertThat(calls).hasSize(2)
    }

    private fun assertSafeFailure(name: String) {
        val failure = runCatching { sign() }.exceptionOrNull()
        assertThat(failure).`as`(name).isNotNull().isNotInstanceOf(CancellationException::class.java)
        assertThat(failure!!.stackTraceToString()).`as`(name).doesNotContain(TOKEN, PAYLOAD, base64(PAYLOAD.toByteArray()), LEAK)
    }

    private fun HttpExchange.reply(
        body: String,
        status: Int = 200,
    ) = use {
        val bytes = body.toByteArray()
        sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        if (bytes.isNotEmpty()) responseBody.write(bytes)
    }

    private companion object {
        const val ACCOUNT = "evidence-signer@plasurf-test.iam.gserviceaccount.com"
        const val TOKEN = "test-only-token"
        const val PAYLOAD = "string-to-sign"
        const val LEAK = "provider-body"
        val SIGNATURE = byteArrayOf(0, 1, -1, 62, 63)

        fun base64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)
    }
}
