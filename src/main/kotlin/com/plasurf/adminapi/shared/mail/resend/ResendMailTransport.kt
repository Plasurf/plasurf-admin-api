package com.plasurf.adminapi.shared.mail.resend

import com.plasurf.adminapi.shared.mail.MailDeliveryStatus
import com.plasurf.adminapi.shared.mail.MailMessage
import com.plasurf.adminapi.shared.mail.MailMetricsPort
import com.plasurf.adminapi.shared.mail.MailProviderLimit
import com.plasurf.adminapi.shared.mail.MailPurpose
import com.plasurf.adminapi.shared.mail.MailTransport
import org.slf4j.LoggerFactory
import tools.jackson.core.JacksonException
import tools.jackson.databind.json.JsonMapper
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpConnectTimeoutException
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import javax.net.ssl.SSLHandshakeException

/**
 * Resend HTTPS API로 메일을 보낸다. 운영 발송기다.
 *
 * - 자동으로 다시 보내지 않는다. 접수 미확인인 메일을 다시 보내면 링크가 두 번 나갈 수 있다.
 * - 리다이렉트를 따라가지 않는다. API 키와 일회용 링크가 다른 주소로 나가지 않게 한다.
 * - 오류 응답의 본문에는 이메일 주소가 들어 있을 수 있어 상태 코드만 로그에 남긴다(plasurf-docs infrastructure/operations.md "로그").
 *   `429`만 본문의 오류 코드를 읽어 한도 초과 지표를 세고, 본문은 남기지 않는다.
 * - 열람·클릭 추적은 요청이 아니라 Resend 도메인 설정에서 끈다.
 *
 * API: https://resend.com/docs/api-reference/emails/send-email
 *
 * @param apiKey 발송 전용 API 키. 헤더에 넣을 수 없는 값이면 JDK가 값을 담은 예외를 던지므로, 부르는 쪽이 먼저 확인한다
 * @param from 발신 주소. 근거: plasurf-docs infrastructure/deployment.md "이메일 발송 · Resend"
 * @param timeout 연결과 응답을 각각 기다리는 시간
 */
class ResendMailTransport(
    private val apiKey: String,
    private val from: String,
    private val timeout: Duration,
    private val metrics: MailMetricsPort,
    private val endpoint: URI = ENDPOINT,
) : MailTransport {
    private val http =
        HttpClient
            .newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(timeout)
            .build()

    /**
     * 성공 응답에 이메일 `id`가 있으면 접수, 요청을 넘기지 못했거나 `4xx`(한도 초과 `429` 포함)면 실패다. 나머지(`5xx`, 응답 유실,
     * `id` 없는 성공 응답)는 받았는지 알 수 없어 접수 미확인이다.
     *
     * 근거: plasurf-docs design/authentication.md "이메일 확인과 발송"
     */
    override fun send(message: MailMessage): MailDeliveryStatus {
        // 본문을 기다리지 않고 헤더만 받으면 돌아온다. 거절이 확인됐는데 본문이 끊겨 접수 미확인이 되지 않게 한다.
        val response =
            try {
                http.send(requestOf(message), HttpResponse.BodyHandlers.ofInputStream())
            } catch (e: IOException) {
                val status = if (neverSent(e)) MailDeliveryStatus.FAILED else MailDeliveryStatus.UNKNOWN
                log.warn("Resend 응답을 받지 못했다: status={}, cause={}", status, e.javaClass.name)
                return status
            }
        if (response.statusCode() == TOO_MANY_REQUESTS) {
            log.warn("Resend가 접수를 확인해 주지 않았다: status={}, http={}", MailDeliveryStatus.FAILED, TOO_MANY_REQUESTS)
            countProviderLimit(message.purpose, response.body())
            return MailDeliveryStatus.FAILED
        }
        val status =
            response.body().use { body ->
                when (response.statusCode()) {
                    in 200..299 -> if (hasEmailId(body)) MailDeliveryStatus.ACCEPTED else MailDeliveryStatus.UNKNOWN
                    in 400..499 -> MailDeliveryStatus.FAILED
                    else -> MailDeliveryStatus.UNKNOWN
                }
            }
        if (status != MailDeliveryStatus.ACCEPTED) {
            log.warn("Resend가 접수를 확인해 주지 않았다: status={}, http={}", status, response.statusCode())
        }
        return status
    }

    /**
     * 본문의 오류 코드로 한도 종류를 세고 본문을 닫는다. 근거: plasurf-docs infrastructure/operations.md "앱에서 보내는 지표"
     *
     * 실패는 이미 확정됐으므로 기다리지 않는다. 여기서 기다리면 본문이 늦을 때 [timeout]을 넘겨 접수 미확인으로 바뀔 수 있다.
     * 본문이 멈추면 [LIMIT_BODY_TIMEOUT] 뒤에 읽기를 끊고 세지 않는다.
     */
    private fun countProviderLimit(
        purpose: MailPurpose,
        body: InputStream,
    ) {
        val reader =
            Thread.ofVirtual().name("mail-limit").start {
                body.use { providerLimitOf(it) }?.let { metrics.providerLimitExceeded(purpose, it) }
            }
        Thread.ofVirtual().name("mail-limit-timeout").start {
            if (!reader.join(LIMIT_BODY_TIMEOUT)) reader.interrupt()
        }
    }

    private fun requestOf(message: MailMessage): HttpRequest {
        val body =
            buildMap {
                put("from", from)
                put("to", listOf(message.to))
                put("subject", message.subject)
                put("text", message.text)
                message.html?.let { put("html", it) }
            }
        return HttpRequest
            .newBuilder(endpoint)
            .timeout(timeout)
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body)))
            .build()
    }

    private companion object {
        val ENDPOINT: URI = URI.create("https://api.resend.com/emails")
        val log = LoggerFactory.getLogger(ResendMailTransport::class.java)
        val json: JsonMapper = JsonMapper.builder().build()

        const val TOO_MANY_REQUESTS = 429
        const val LIMIT_BODY_BYTES = 16 * 1024
        val LIMIT_BODY_TIMEOUT: Duration = Duration.ofSeconds(2)

        // 오류 코드: https://resend.com/docs/api-reference/errors
        val PROVIDER_LIMITS =
            mapOf(
                "rate_limit_exceeded" to MailProviderLimit.REQUEST_RATE,
                "daily_quota_exceeded" to MailProviderLimit.DAILY_QUOTA,
                "monthly_quota_exceeded" to MailProviderLimit.MONTHLY_QUOTA,
            )

        /** @return 본문의 `name`이 아는 한도 코드가 아니거나 본문을 읽지 못하면 `null` */
        fun providerLimitOf(body: InputStream): MailProviderLimit? =
            try {
                val name = json.readTree(body.readNBytes(LIMIT_BODY_BYTES))?.get("name")
                name?.takeIf { it.isString }?.let { PROVIDER_LIMITS[it.stringValue()] }
            } catch (e: IOException) {
                null
            } catch (e: JacksonException) {
                null
            }

        /** 연결이나 TLS 협상에서 끝나 요청을 넘기지 않은 것이 확실한 경우. */
        fun neverSent(e: IOException) = e is ConnectException || e is HttpConnectTimeoutException || e is SSLHandshakeException

        fun hasEmailId(body: InputStream): Boolean =
            try {
                val id = json.readTree(body.readBytes())?.get("id")
                id != null && id.isString && id.stringValue().isNotBlank()
            } catch (e: IOException) {
                false
            } catch (e: JacksonException) {
                false
            }
    }
}
