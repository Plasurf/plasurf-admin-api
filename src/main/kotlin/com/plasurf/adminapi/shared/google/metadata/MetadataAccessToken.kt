package com.plasurf.adminapi.shared.google.metadata

import kotlinx.coroutines.future.await
import tools.jackson.core.JacksonException
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

/**
 * 이 서버의 실행 계정으로 Google API를 부를 액세스 토큰. 메타데이터 서버가 토큰을 캐시하므로 앱에 따로 보관하지 않고 쓸 때마다 받는다.
 *
 * - 기다리는 시간은 부르는 쪽이 코루틴 제한 시간으로 정한다.
 * - 토큰과 응답 본문을 예외 메시지에 남기지 않는다.
 *
 * @param http 리다이렉트를 따라가지 않는 클라이언트여야 한다
 */
class MetadataAccessToken(
    private val http: HttpClient,
    private val metadata: URI = METADATA,
) {
    suspend fun get(): String {
        val request = HttpRequest.newBuilder(metadata.resolve(TOKEN_PATH)).header("Metadata-Flavor", "Google").build()
        val response = http.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray()).await()
        check(response.statusCode() == 200) { "액세스 토큰을 받지 못했다: http=${response.statusCode()}" }
        val token =
            try {
                json.readTree(response.body()).path("access_token")
            } catch (e: JacksonException) {
                // Jackson의 메시지에는 본문 일부가 들어갈 수 있어 원인으로 달지 않는다.
                error("액세스 토큰 응답을 해석하지 못했다")
            }
        // 헤더에 넣을 수 없는 문자가 있으면 JDK가 값 전체를 예외 메시지에 넣는다. 먼저 확인한다.
        check(token.isString && HEADER_VALUE.matches(token.stringValue())) { "액세스 토큰이 없거나 형식이 잘못됐다" }
        return token.stringValue()
    }

    companion object {
        val METADATA: URI = URI.create("http://metadata.google.internal")
        private const val TOKEN_PATH = "/computeMetadata/v1/instance/service-accounts/default/token"
        private val HEADER_VALUE = Regex("[\\x21-\\x7e]+")
        private val json: JsonMapper = JsonMapper.builder().build()
    }
}
