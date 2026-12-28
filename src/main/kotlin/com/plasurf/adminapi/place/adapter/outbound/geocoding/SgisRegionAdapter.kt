package com.plasurf.adminapi.place.adapter.outbound.geocoding

import com.plasurf.adminapi.place.application.port.outbound.FindRegionPort
import com.plasurf.adminapi.place.domain.ConfirmedRegion
import com.plasurf.adminapi.place.domain.GeoPosition
import kotlinx.coroutines.future.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Clock
import java.time.Duration
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.toKotlinDuration

/**
 * SGIS 리버스 지오코딩(WGS84)으로 행정구역을 확인한다. 근거: plasurf-docs design/external-integrations.md "장소 행정구역 조회"
 *
 * API: https://sgis.mods.go.kr/developer/upload/doc/SGIS_OpenAPI_%EC%A0%95%EC%9D%98%EC%84%9C.pdf (1. 인증, 20. 리버스 지오코딩(WGS84))
 *
 * - 인증 정보와 토큰이 주소의 쿼리로 나간다. 요청 주소와 응답 본문, 예외 메시지를 로그에 남기지 않는다.
 * - 같은 이유로 리다이렉트를 따라가지 않는다.
 * - 토큰은 만료될 때까지 이 인스턴스에서 다시 쓴다.
 *
 * @param timeout 토큰 발급을 포함해 조회 한 번을 기다리는 시간
 */
class SgisRegionAdapter(
    private val consumerKey: String,
    private val consumerSecret: String,
    private val timeout: Duration,
    private val clock: Clock,
    private val baseUri: URI = BASE_URI,
) : FindRegionPort {
    private val http =
        HttpClient
            .newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(timeout)
            .build()
    private val tokenLock = Mutex()
    private var token: Token? = null

    override suspend fun regionAt(position: GeoPosition): ConfirmedRegion? =
        try {
            val answer = withTimeoutOrNull(timeout.toKotlinDuration()) { Answer(find(position)) }
            if (answer == null) log.warn("SGIS 조회가 제한 시간 안에 끝나지 않았다: timeout={}", timeout)
            answer?.region
        } catch (e: CancellationException) {
            throw e
        } catch (e: SgisException) {
            log.warn("SGIS 조회가 실패했다: {}", e.message)
            null
        } catch (e: Exception) {
            log.warn("SGIS 조회가 실패했다: cause={}", e.javaClass.name)
            null
        }

    private suspend fun find(position: GeoPosition): ConfirmedRegion? {
        val token = currentToken(rejected = null)
        val first = reverseGeocode(position, token)
        // 정의서는 -401을 필수 파라미터 누락으로만 설명한다. 만료 전에 무효가 된 토큰일 수 있어 새로 발급해 한 번만 더 조회한다.
        val body = if (first.errorCode() == UNAUTHORIZED) reverseGeocode(position, currentToken(rejected = token)) else first
        return when (val code = body.errorCode()) {
            SUCCESS -> regionOf(body)
            NO_RESULT -> null
            else -> throw SgisException("api=rgeocodewgs84, errCd=$code")
        }
    }

    private suspend fun reverseGeocode(
        position: GeoPosition,
        token: Token,
    ) = get(
        "addr/rgeocodewgs84.json",
        "accessToken" to token.value,
        "x_coor" to position.longitude.toPlainText(),
        "y_coor" to position.latitude.toPlainText(),
        "addr_type" to ADMINISTRATIVE_DONG,
    )

    /** 쓸 수 있는 토큰. [rejected]는 SGIS가 거절한 토큰이라 다시 쓰지 않는다. 동시에 여러 조회가 와도 한 번만 발급한다. */
    private suspend fun currentToken(rejected: Token?): Token =
        tokenLock.withLock {
            token?.takeIf { it != rejected && clock.instant() < it.expiresAt - EXPIRY_MARGIN }
                ?: issueToken().also { token = it }
        }

    private suspend fun issueToken(): Token {
        val body = get("auth/authentication.json", "consumer_key" to consumerKey, "consumer_secret" to consumerSecret)
        val code = body.errorCode()
        val value = body.path("result").textOrNull("accessToken")
        // 정의서의 설명은 "초"지만 예시 값은 밀리초다.
        val expiresAt = body.path("result").textOrNull("accessTimeout")?.toLongOrNull()
        if (code != SUCCESS || value == null || expiresAt == null) throw SgisException("api=authentication, errCd=$code")
        return Token(value, Instant.ofEpochMilli(expiresAt))
    }

    private suspend fun get(
        path: String,
        vararg parameters: Pair<String, String>,
    ): JsonNode {
        val query = parameters.joinToString("&") { (name, value) -> "$name=${URLEncoder.encode(value, Charsets.UTF_8)}" }
        val request = HttpRequest.newBuilder(baseUri.resolve("$path?$query")).timeout(timeout).build()
        val response = http.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray()).await()
        if (response.statusCode() != 200) throw SgisException("api=${path.substringAfter('/')}, http=${response.statusCode()}")
        return json.readTree(response.body())
    }

    private fun regionOf(body: JsonNode): ConfirmedRegion? {
        val area = body.path("result").path(0)
        val sidoCode = area.textOrNull("sido_cd")
        val sigunguCode = area.textOrNull("sgg_cd")
        return ConfirmedRegion.of(
            sido = area.textOrNull("sido_nm"),
            sigungu = area.textOrNull("sgg_nm"),
            sigunguCode = if (sidoCode != null && sigunguCode != null) sidoCode + sigunguCode else null,
            eupmyeondong = area.textOrNull("emdong_nm"),
        )
    }

    /** 결과 없음과 시간 초과를 나눈다. */
    private class Answer(
        val region: ConfirmedRegion?,
    )

    private class Token(
        val value: String,
        val expiresAt: Instant,
    )

    /** @param message 로그에 남으므로 인증 정보와 응답 본문을 넣지 않는다 */
    private class SgisException(
        message: String,
    ) : RuntimeException(message)

    private companion object {
        val BASE_URI: URI = URI.create("https://sgisapi.mods.go.kr/OpenAPI3/")
        val EXPIRY_MARGIN: Duration = Duration.ofMinutes(1)

        const val ADMINISTRATIVE_DONG = "20"
        const val SUCCESS = 0
        const val NO_RESULT = -100
        const val UNAUTHORIZED = -401

        val log = LoggerFactory.getLogger(SgisRegionAdapter::class.java)
        val json: JsonMapper = JsonMapper.builder().build()

        /** `errCd`. 없거나 숫자가 아니면 `null`이고, 부르는 쪽에서 실패로 본다. */
        fun JsonNode.errorCode(): Int? = path("errCd").takeIf { it.isIntegralNumber }?.intValue()

        fun JsonNode.textOrNull(name: String): String? =
            path(name)
                .takeIf { it.isString }
                ?.stringValue()
                ?.trim()
                ?.ifEmpty { null }

        // 지수 표기(1.0E-4)로 보내지 않는다.
        fun Double.toPlainText(): String = toBigDecimal().toPlainString()
    }
}
