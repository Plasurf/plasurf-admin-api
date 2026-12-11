package com.plasurf.adminapi.shared.adapter.inbound.web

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
 * Writes [ErrorResponse] bodies. Every error path (exception handler, security entry point, access denied handler)
 * goes through here so the body, `X-Request-Id` and `Cache-Control` stay the same (REVIEW.md R-07).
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

    /** The id issued by [RequestIdFilter]; a new one if the filter did not run, so header and body still match. */
    private fun requestIdOf(exchange: ServerWebExchange): String =
        exchange.getAttribute<String>(RequestIdFilter.REQUEST_ID_ATTRIBUTE)
            ?: UUID.randomUUID().toString().also { exchange.attributes[RequestIdFilter.REQUEST_ID_ATTRIBUTE] = it }

    private companion object {
        const val REQUEST_ID_HEADER = "X-Request-Id"
    }
}
