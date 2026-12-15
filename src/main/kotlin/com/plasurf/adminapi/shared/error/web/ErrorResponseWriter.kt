package com.plasurf.adminapi.shared.error.web

import com.plasurf.adminapi.shared.web.RequestIdFilter
import org.springframework.http.CacheControl
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatusCode
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.server.ServerWebExchange
import reactor.core.publisher.Mono
import tools.jackson.databind.json.JsonMapper
import java.util.UUID

/**
 * [ErrorResponse] 본문을 쓴다. 모든 오류 경로(예외 처리기, 보안 entry point, 접근 거절 처리기)가 여기를 거쳐서
 * 본문, `X-Request-Id`, `Cache-Control`이 항상 같다 (REVIEW.md R-07).
 */
@Component
class ErrorResponseWriter(
    private val jsonMapper: JsonMapper,
) {
    fun write(
        exchange: ServerWebExchange,
        status: HttpStatusCode,
        code: String,
        message: String,
        fieldErrors: List<FieldErrorView>? = null,
        details: Map<String, Any?>? = null,
        extraHeaders: HttpHeaders? = null,
    ): Mono<Void> {
        val response = exchange.response
        val requestId = requestIdOf(exchange)
        val body =
            jsonMapper.writeValueAsBytes(
                ErrorResponse(
                    code = code,
                    message = message,
                    requestId = requestId,
                    fieldErrors = fieldErrors?.takeIf { it.isNotEmpty() },
                    details = details?.takeIf { it.isNotEmpty() },
                ),
            )
        response.statusCode = status
        response.headers.apply {
            extraHeaders?.forEach { name, values -> put(name, values) }
            contentType = MediaType.APPLICATION_JSON
            cacheControl = CacheControl.noStore().cachePrivate().headerValue
            set(REQUEST_ID_HEADER, requestId)
        }
        return response.writeWith(Mono.just(response.bufferFactory().wrap(body)))
    }

    /** [RequestIdFilter]가 발급한 ID. 필터가 돌지 않았으면 새로 발급해 헤더와 본문의 값을 맞춘다. */
    private fun requestIdOf(exchange: ServerWebExchange): String =
        exchange.getAttribute<String>(RequestIdFilter.REQUEST_ID_ATTRIBUTE)
            ?: UUID.randomUUID().toString().also { exchange.attributes[RequestIdFilter.REQUEST_ID_ATTRIBUTE] = it }

    private companion object {
        const val REQUEST_ID_HEADER = "X-Request-Id"
    }
}
