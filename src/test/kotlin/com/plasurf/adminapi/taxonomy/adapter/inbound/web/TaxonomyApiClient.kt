package com.plasurf.adminapi.taxonomy.adapter.inbound.web

import org.assertj.core.api.Assertions.assertThat
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.test.web.reactive.server.WebTestClient
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.URLEncoder

/** 카테고리·레이블 API 테스트의 HTTP 호출과 응답 확인. 본문은 JSON 원문으로 보내 타입이 틀린 값과 null도 보낼 수 있게 한다. */
class TaxonomyApiClient(
    private val port: Int,
    private val jsonMapper: JsonMapper,
) {
    fun call(
        method: HttpMethod,
        uri: String,
        token: String,
        body: String? = null,
        origin: String? = ALLOWED_ORIGIN,
    ): WebTestClient.ResponseSpec {
        val request =
            WebTestClient
                .bindToServer()
                .baseUrl("http://localhost:$port")
                .build()
                .method(method)
                // 문자열 URI를 넘기면 WebTestClient가 인코딩한 값을 한 번 더 인코딩한다. 만든 URI를 그대로 넘긴다.
                .uri(URI.create("http://localhost:$port$uri"))
                .cookie("plasurf_admin_session", token)
                .headers { headers -> origin?.let { headers.set(HttpHeaders.ORIGIN, it) } }
        return if (body == null) request.exchange() else request.contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange()
    }

    /** 성공 응답의 본문. 상태와 `Cache-Control: no-store, private`을 확인한다. */
    fun success(
        status: Int,
        method: HttpMethod,
        uri: String,
        token: String,
        body: String? = null,
    ): JsonNode =
        read(
            call(method, uri, token, body)
                .expectStatus()
                .isEqualTo(status)
                .expectHeader()
                .valueEquals(HttpHeaders.CACHE_CONTROL, "no-store, private"),
        )

    /** 오류 응답의 본문. 상태와 `code`를 확인한다. */
    fun error(
        status: Int,
        code: String,
        method: HttpMethod,
        uri: String,
        token: String,
        body: String? = null,
    ): JsonNode {
        val error = read(call(method, uri, token, body).expectStatus().isEqualTo(status))
        assertThat(error["code"].asString()).`as`("$method $uri $body").isEqualTo(code)
        return error
    }

    /** `fieldErrors`를 `field:code` 목록으로. 없으면 빈 목록이다. */
    fun fieldErrors(error: JsonNode): List<String> =
        error["fieldErrors"]?.let { errors ->
            (0 until errors.size()).map { "${errors[it]["field"].asString()}:${errors[it]["code"].asString()}" }
        }
            ?: emptyList()

    /** 커서를 따라 끝까지 읽은 모든 항목의 `code`. */
    fun allCodes(
        path: String,
        token: String,
        limit: Int,
    ): List<String> {
        val codes = mutableListOf<String>()
        var cursor: String? = null
        do {
            val query = "?limit=$limit" + (cursor?.let { "&cursor=${encode(it)}" } ?: "")
            val page = success(200, HttpMethod.GET, path + query, token)
            assertThat(page["items"].size()).isLessThanOrEqualTo(limit)
            (0 until page["items"].size()).forEach { codes += page["items"][it]["code"].asString() }
            cursor = page["nextCursor"].takeUnless { it.isNull }?.asString()
        } while (cursor != null)
        return codes
    }

    fun encode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8).replace("+", "%20")

    private fun read(spec: WebTestClient.ResponseSpec): JsonNode =
        jsonMapper.readTree(spec.expectBody().returnResult().responseBodyContent!!)

    companion object {
        const val ALLOWED_ORIGIN = "https://admin.plasurf.com"
    }
}
