package com.plasurf.adminapi.shared.adapter.inbound.web

import com.plasurf.adminapi.shared.domain.DomainException
import com.plasurf.adminapi.shared.domain.ErrorKind
import org.slf4j.LoggerFactory
import org.springframework.core.annotation.Order
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.security.access.AccessDeniedException
import org.springframework.stereotype.Component
import org.springframework.web.server.ResponseStatusException
import org.springframework.web.server.ServerWebExchange
import org.springframework.web.server.WebExceptionHandler
import reactor.core.publisher.Mono
import kotlin.math.ceil

/**
 * Turns every exception that reaches the web layer into the contract error body.
 *
 * Runs before Spring Boot's default error handler (order -1) so controller exceptions, routing errors
 * (404, 405, 415) and request decoding errors all use [ErrorResponse]. Security filter failures are written by
 * [SessionUnavailableEntryPoint] and [ForbiddenAccessDeniedHandler] through the same [ErrorResponseWriter].
 */
@Component
@Order(-2)
class ApiErrorHandler(
    private val writer: ErrorResponseWriter,
) : WebExceptionHandler {
    override fun handle(
        exchange: ServerWebExchange,
        ex: Throwable,
    ): Mono<Void> {
        if (exchange.response.isCommitted) return Mono.error(ex)
        return when (ex) {
            is DomainException -> writeDomain(exchange, ex)
            is ResponseStatusException -> writeCommon(exchange, CommonError.forStatus(ex.statusCode.value()), ex.headers, ex)
            is AccessDeniedException -> writeCommon(exchange, CommonError.FORBIDDEN, null, ex)
            else -> writeCommon(exchange, CommonError.INTERNAL_ERROR, null, ex)
        }
    }

    private fun writeDomain(
        exchange: ServerWebExchange,
        ex: DomainException,
    ): Mono<Void> {
        val status = statusOf(ex.kind)
        if (status.is5xxServerError) logServerError(exchange, ex)
        val headers =
            ex.retryAfter?.let { retryAfter ->
                HttpHeaders().apply {
                    set(
                        HttpHeaders.RETRY_AFTER,
                        ceil(retryAfter.toMillis() / 1000.0).toLong().coerceAtLeast(1).toString(),
                    )
                }
            }
        return writer.write(
            exchange = exchange,
            status = status,
            code = ex.code,
            message = ex.clientMessage,
            fieldErrors = ex.fieldErrors.map { FieldErrorView(it.field, it.code) },
            details = ex.details,
            extraHeaders = headers,
        )
    }

    private fun writeCommon(
        exchange: ServerWebExchange,
        error: CommonError,
        headers: HttpHeaders?,
        cause: Throwable,
    ): Mono<Void> {
        if (error.status.is5xxServerError) logServerError(exchange, cause)
        return writer.write(exchange, error.status, error.code, error.message, extraHeaders = headers)
    }

    /** Logs only the request id and the exception; never request bodies or headers (REVIEW.md R-08). */
    private fun logServerError(
        exchange: ServerWebExchange,
        ex: Throwable,
    ) {
        log.error("Request {} failed", exchange.getAttribute<String>(RequestIdFilter.REQUEST_ID_ATTRIBUTE), ex)
    }

    private companion object {
        val log = LoggerFactory.getLogger(ApiErrorHandler::class.java)

        fun statusOf(kind: ErrorKind): HttpStatus =
            when (kind) {
                ErrorKind.INVALID -> HttpStatus.BAD_REQUEST
                ErrorKind.UNAUTHENTICATED -> HttpStatus.UNAUTHORIZED
                ErrorKind.FORBIDDEN -> HttpStatus.FORBIDDEN
                ErrorKind.NOT_FOUND -> HttpStatus.NOT_FOUND
                ErrorKind.CONFLICT -> HttpStatus.CONFLICT
                ErrorKind.RATE_LIMITED -> HttpStatus.TOO_MANY_REQUESTS
                ErrorKind.UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE
            }
    }
}
