package com.plasurf.adminapi.shared.error.web

import com.plasurf.adminapi.shared.error.DomainException
import com.plasurf.adminapi.shared.error.ErrorKind
import com.plasurf.adminapi.shared.web.withRequestLog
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
 * 웹 계층까지 올라온 모든 예외를 계약의 오류 본문으로 바꾼다.
 *
 * Spring Boot 기본 오류 처리기(order -1)보다 먼저 돌아서, 컨트롤러 예외, 라우팅 오류(404, 405, 415), 요청 해석 오류가
 * 모두 [ErrorResponse]를 쓴다. `@RestControllerAdvice`는 컨트롤러 밖의 오류를 잡지 못해 쓰지 않았다.
 * 보안 필터의 실패는 [SessionUnavailableEntryPoint]와 [ForbiddenAccessDeniedHandler]가 같은 [ErrorResponseWriter]로 쓴다.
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

    /**
     * 요청 ID(로그 필드)와 예외만 남긴다. 요청 본문과 헤더는 남기지 않는다 (REVIEW.md R-08).
     * 여기는 컨트롤러의 코루틴 밖이라 요청의 로그 값을 직접 붙인다.
     */
    private fun logServerError(
        exchange: ServerWebExchange,
        ex: Throwable,
    ) {
        exchange.withRequestLog { log.error("요청 처리 중 서버 오류", ex) }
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
