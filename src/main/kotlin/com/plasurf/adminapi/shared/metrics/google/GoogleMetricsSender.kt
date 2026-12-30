package com.plasurf.adminapi.shared.metrics.google

import com.plasurf.adminapi.shared.google.metadata.MetadataAccessToken
import io.micrometer.registry.otlp.OtlpMetricsSender
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.future.await
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import kotlin.time.toKotlinDuration

/**
 * OTLP 지표를 Google Telemetry API에 보낸다. 만료되는 토큰을 요청마다 넣으려고 Spring Boot의 전송기 대신 쓴다. 회원 API와 같은 방식이다.
 * 근거: plasurf-docs infrastructure/operations.md "수집 방식", "앱에서 보내는 지표"
 *
 * API: https://docs.cloud.google.com/stackdriver/docs/reference/telemetry/v1.metrics.post
 *
 * - 다시 보내지 않는다. 누적값이라 다음 전송에서 메워진다. 전송이 겹치지 않게 하는 것은 Micrometer(`PushMeterRegistry`)가 맡는다.
 * - [send]는 예외를 던지지 않는다. 던지면 Micrometer가 예외 메시지와 스택을 전송마다 로그에 남긴다. 여기서 종류만 한 줄 남긴다.
 * - 부르는 쪽은 Micrometer의 전송 스레드라 막고 기다려도 요청 처리에 영향이 없다.
 *
 * @param timeout 토큰 발급부터 응답을 다 받을 때까지. 앱이 끝날 때도 마지막 전송을 이만큼 기다린다
 * @param endpoint 토큰을 보내도 되는 주소. 다른 주소로는 보내지 않는다
 */
class GoogleMetricsSender(
    private val http: HttpClient,
    private val accessToken: MetadataAccessToken,
    private val timeout: Duration = TIMEOUT,
    private val endpoint: String = ENDPOINT,
) : OtlpMetricsSender {
    override fun send(request: OtlpMetricsSender.Request) {
        val problem =
            try {
                runBlocking { withTimeoutOrNull(timeout.toKotlinDuration()) { export(request) } ?: "TIMEOUT" }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                "INTERRUPTED"
            } catch (e: Exception) {
                // 예외 메시지에 주소나 헤더가 들어 있을 수 있어 종류만 남긴다.
                e.javaClass.simpleName
            }
        if (problem != ACCEPTED) log.warn("지표를 보내지 못했다: reason={}", problem)
    }

    /** @return 모두 받아들였으면 [ACCEPTED], 아니면 로그에 남길 이유 */
    private suspend fun export(request: OtlpMetricsSender.Request): String {
        if (request.address != endpoint) return "UNEXPECTED_ADDRESS"
        val token =
            try {
                accessToken.get()
            } catch (e: IllegalStateException) {
                // 시한이 지나 취소된 것도 IllegalStateException이다. 그대로 올린다.
                if (e is CancellationException) throw e
                return "TOKEN_REJECTED"
            }
        val message = HttpRequest.newBuilder(URI.create(endpoint)).POST(HttpRequest.BodyPublishers.ofByteArray(request.metricsData))
        request.headers.forEach(message::setHeader)
        message.setHeader("Content-Type", "application/x-protobuf")
        message.setHeader("Authorization", "Bearer $token")
        val response = http.sendAsync(message.build(), HttpResponse.BodyHandlers.ofByteArray()).await()
        return when {
            response.statusCode() !in 200..299 -> "HTTP_${response.statusCode()}"

            // 일부 값만 거절해도 200이고, 그때만 본문(partial_success)에 내용이 있다. 비었으면 0바이트나 2바이트다. 내용은 남기지 않는다.
            // 근거: https://opentelemetry.io/docs/specs/otlp/ "Partial Success"
            response.body().size > EMPTY_RESPONSE_BYTES -> "PARTIALLY_REJECTED"

            else -> ACCEPTED
        }
    }

    companion object {
        const val ENDPOINT = "https://telemetry.googleapis.com/v1/metrics"
        private const val ACCEPTED = "ACCEPTED"
        private const val EMPTY_RESPONSE_BYTES = 2

        // Cloud Run은 종료 신호 10초 뒤 강제로 끈다. 마지막 전송이 재설정 메일의 마무리(최대 6초)와 이 시간을 나눠 쓰므로 짧게 둔다.
        private val TIMEOUT: Duration = Duration.ofSeconds(2)
        private val log = LoggerFactory.getLogger(GoogleMetricsSender::class.java)
    }
}
