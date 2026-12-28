package com.plasurf.adminapi.shared.storage.iam

import com.plasurf.adminapi.shared.storage.gcs.BlobSigner
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withTimeoutOrNull
import tools.jackson.core.JacksonException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.Base64
import kotlin.time.toKotlinDuration

/**
 * IAM Service Account Credentials API의 `signBlob`으로 [serviceAccount]의 시스템 관리 키를 써서 서명한다. 앱은 키를 갖지 않는다.
 * 근거: plasurf-docs infrastructure/deployment.md "신고 증빙 사진의 URL 서명"
 *
 * API: https://docs.cloud.google.com/iam/docs/reference/credentials/rest/v1/projects.serviceAccounts/signBlob
 *
 * - 이 서버의 실행 계정으로 호출한다. 액세스 토큰은 메타데이터 서버에서 서명할 때마다 받는다. 메타데이터 서버가 토큰을 캐시하므로
 *   앱에 따로 보관하지 않는다.
 * - 토큰, 서명할 내용, 응답 본문을 예외 메시지에 남기지 않는다. 같은 이유로 리다이렉트를 따라가지 않는다.
 *
 * @param timeout 토큰 발급을 포함해 서명 한 번을 기다리는 시간
 */
class IamBlobSigner(
    private val serviceAccount: String,
    private val timeout: Duration,
    private val metadata: URI = METADATA,
    private val credentials: URI = CREDENTIALS,
) : BlobSigner {
    private val http =
        HttpClient
            .newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(timeout)
            .build()

    // withTimeout의 예외는 코루틴 취소라 요청이 취소된 것처럼 처리된다. 일반 예외로 바꾼다.
    override suspend fun sign(bytes: ByteArray): ByteArray =
        withTimeoutOrNull(timeout.toKotlinDuration()) { signWith(accessToken(), bytes) }
            ?: error("IAM 서명이 제한 시간($timeout) 안에 끝나지 않았다")

    private suspend fun accessToken(): String {
        val request = HttpRequest.newBuilder(metadata.resolve(TOKEN_PATH)).header("Metadata-Flavor", "Google")
        val token = call("token", request).requiredText("token", "access_token")
        // 헤더에 넣을 수 없는 문자가 있으면 JDK가 값 전체를 예외 메시지에 넣는다. 먼저 확인한다.
        check(HEADER_VALUE.matches(token)) { "IAM 서명에 쓸 토큰의 형식이 잘못됐다" }
        return token
    }

    private suspend fun signWith(
        token: String,
        bytes: ByteArray,
    ): ByteArray {
        val body = json.writeValueAsBytes(mapOf("payload" to Base64.getEncoder().encodeToString(bytes)))
        val request =
            HttpRequest
                // 프로젝트 자리는 늘 `-`다. 프로젝트 ID를 넣으면 거절한다.
                .newBuilder(credentials.resolve("/v1/projects/-/serviceAccounts/$serviceAccount:signBlob"))
                .header("Authorization", "Bearer $token")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
        return Base64.getDecoder().decode(call("signBlob", request).requiredText("signBlob", "signedBlob"))
    }

    private suspend fun call(
        api: String,
        request: HttpRequest.Builder,
    ): JsonNode {
        val response = http.sendAsync(request.timeout(timeout).build(), HttpResponse.BodyHandlers.ofByteArray()).await()
        check(response.statusCode() == 200) { "IAM 서명이 실패했다: api=$api, http=${response.statusCode()}" }
        return try {
            json.readTree(response.body())
        } catch (e: JacksonException) {
            // Jackson의 메시지에는 본문 일부가 들어갈 수 있어 원인으로 달지 않는다.
            error("IAM 서명 응답을 해석하지 못했다: api=$api")
        }
    }

    private fun JsonNode.requiredText(
        api: String,
        name: String,
    ): String =
        path(name).takeIf { it.isString }?.stringValue()?.ifEmpty { null }
            ?: error("IAM 서명 응답에 $name 이 없다: api=$api")

    private companion object {
        val METADATA: URI = URI.create("http://metadata.google.internal")
        val CREDENTIALS: URI = URI.create("https://iamcredentials.googleapis.com")
        const val TOKEN_PATH = "/computeMetadata/v1/instance/service-accounts/default/token"
        val HEADER_VALUE = Regex("[\\x21-\\x7e]+")
        val json: JsonMapper = JsonMapper.builder().build()
    }
}
