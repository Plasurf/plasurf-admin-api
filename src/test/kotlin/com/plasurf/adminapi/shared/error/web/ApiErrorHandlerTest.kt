package com.plasurf.adminapi.shared.error.web

import com.plasurf.adminapi.shared.error.DomainException
import com.plasurf.adminapi.shared.error.ErrorKind
import com.plasurf.adminapi.shared.error.FieldError
import com.plasurf.adminapi.shared.web.RequestIdFilter
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.mock.http.server.reactive.MockServerHttpRequest
import org.springframework.mock.web.server.MockServerWebExchange
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.web.server.MethodNotAllowedException
import org.springframework.web.server.ResponseStatusException
import org.springframework.web.server.ServerWebInputException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.Duration

// Contract: plasurf-docs design/api/README.md "오류와 재시도", openapi/common.yaml Error
class ApiErrorHandlerTest {
    private val jsonMapper = JsonMapper.builder().build()
    private val writer = ErrorResponseWriter(jsonMapper)
    private val handler = ApiErrorHandler(writer)

    @Test
    @DisplayName("업무 예외는 종류에 맞는 상태와 계약 코드, fieldErrors, details로 응답하고 requestId는 X-Request-Id와 같다")
    fun domainExceptionUsesKindStatusAndContractFields() {
        val exchange = exchange()
        val ex =
            DomainException(
                kind = ErrorKind.CONFLICT,
                code = "CATEGORY_STILL_PRIMARY",
                clientMessage = "대표 카테고리로 쓰는 장소가 있습니다.",
                fieldErrors = listOf(FieldError("active", "STILL_PRIMARY")),
                details = mapOf("affectedPlaceCount" to 3),
            )

        handler.handle(exchange, ex).block()

        assertThat(exchange.response.statusCode).isEqualTo(HttpStatus.CONFLICT)
        val body = body(exchange)
        assertThat(body["code"].asString()).isEqualTo("CATEGORY_STILL_PRIMARY")
        assertThat(body["message"].asString()).isEqualTo("대표 카테고리로 쓰는 장소가 있습니다.")
        assertThat(body["requestId"].asString()).isEqualTo("req-1").isEqualTo(exchange.response.headers.getFirst("X-Request-Id"))
        assertThat(body["fieldErrors"][0]["field"].asString()).isEqualTo("active")
        assertThat(body["fieldErrors"][0]["code"].asString()).isEqualTo("STILL_PRIMARY")
        assertThat(body["details"]["affectedPlaceCount"].asInt()).isEqualTo(3)
    }

    @Test
    @DisplayName("오류 응답은 JSON이고 Cache-Control: private, no-store를 붙인다")
    fun errorResponseIsPrivateNoStoreJson() {
        val exchange = exchange()

        handler.handle(exchange, DomainException(ErrorKind.NOT_FOUND, "NOT_FOUND", "요청한 대상을 찾을 수 없습니다.")).block()

        val headers = exchange.response.headers
        assertThat(headers.contentType.toString()).isEqualTo("application/json")
        assertThat(headers.cacheControl).contains("no-store").contains("private")
    }

    @Test
    @DisplayName("fieldErrors와 details가 비어 있으면 본문에서 뺀다")
    fun emptyOptionalFieldsAreOmitted() {
        val exchange = exchange()

        handler.handle(exchange, DomainException(ErrorKind.INVALID, "PLACE_INVALID", "입력값을 확인해 주세요.")).block()

        val body = body(exchange)
        assertThat(body.has("fieldErrors")).isFalse()
        assertThat(body.has("details")).isFalse()
    }

    @Test
    @DisplayName("시도 제한 예외는 429와 올림한 초 단위 Retry-After를 보낸다")
    fun rateLimitedSendsRetryAfterRoundedUp() {
        val exchange = exchange()
        val ex = DomainException(ErrorKind.RATE_LIMITED, "LOGIN_RATE_LIMITED", "잠시 후 다시 시도해 주세요.", retryAfter = Duration.ofMillis(1_200))

        handler.handle(exchange, ex).block()

        assertThat(exchange.response.statusCode).isEqualTo(HttpStatus.TOO_MANY_REQUESTS)
        assertThat(exchange.response.headers.getFirst("Retry-After")).isEqualTo("2")
    }

    @Test
    @DisplayName("요청 본문 해석 실패 같은 입력 오류는 fieldErrors 없이 400 VALIDATION_FAILED로 응답한다")
    fun inputErrorIsValidationFailedWithoutFieldErrors() {
        val exchange = exchange()

        handler.handle(exchange, ServerWebInputException("Failed to read HTTP message")).block()

        assertThat(exchange.response.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        val body = body(exchange)
        assertThat(body["code"].asString()).isEqualTo("VALIDATION_FAILED")
        assertThat(body.has("fieldErrors")).isFalse()
    }

    @Test
    @DisplayName("지원하지 않는 메서드는 405 METHOD_NOT_ALLOWED와 Allow 헤더로 응답한다")
    fun methodNotAllowedKeepsAllowHeader() {
        val exchange = exchange()

        handler.handle(exchange, MethodNotAllowedException(HttpMethod.DELETE, listOf(HttpMethod.GET))).block()

        assertThat(exchange.response.statusCode).isEqualTo(HttpStatus.METHOD_NOT_ALLOWED)
        assertThat(body(exchange)["code"].asString()).isEqualTo("METHOD_NOT_ALLOWED")
        assertThat(exchange.response.headers.allow).containsExactly(HttpMethod.GET)
    }

    @Test
    @DisplayName("없는 경로는 404 NOT_FOUND, 권한 거절은 403 FORBIDDEN으로 응답한다")
    fun notFoundAndForbiddenUseCommonCodes() {
        val notFound = exchange()
        handler.handle(notFound, ResponseStatusException(HttpStatus.NOT_FOUND)).block()
        assertThat(notFound.response.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
        assertThat(body(notFound)["code"].asString()).isEqualTo("NOT_FOUND")

        val forbidden = exchange()
        handler.handle(forbidden, AccessDeniedException("role missing")).block()
        assertThat(forbidden.response.statusCode).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(body(forbidden)["code"].asString()).isEqualTo("FORBIDDEN")
    }

    @Test
    @DisplayName("예상하지 못한 예외는 500 INTERNAL_ERROR로 응답하고 내부 원인을 본문에 드러내지 않는다")
    fun unexpectedExceptionHidesInternalCause() {
        val exchange = exchange()

        handler.handle(exchange, IllegalStateException("connection to db failed: password=secret")).block()

        assertThat(exchange.response.statusCode).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR)
        assertThat(body(exchange)["code"].asString()).isEqualTo("INTERNAL_ERROR")
        assertThat(rawBody(exchange)).doesNotContain("secret").doesNotContain("IllegalStateException")
    }

    @Test
    @DisplayName("요청 ID가 없으면 새로 발급해 본문과 X-Request-Id 헤더에 같은 값을 넣는다")
    fun missingRequestIdIsIssuedOnce() {
        val exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/v1/me"))

        handler.handle(exchange, ResponseStatusException(HttpStatus.NOT_FOUND)).block()

        val header = exchange.response.headers.getFirst("X-Request-Id")
        assertThat(header).isNotBlank()
        assertThat(body(exchange)["requestId"].asString()).isEqualTo(header)
    }

    @Test
    @DisplayName("보안 필터의 인증 실패는 401 SESSION_UNAVAILABLE, 접근 거절은 403 FORBIDDEN으로 같은 본문 형식을 쓴다")
    fun securityHandlersUseSameErrorBody() {
        val unauthenticated = exchange()
        SessionUnavailableEntryPoint(writer).commence(unauthenticated, BadCredentialsException("no session")).block()
        assertThat(unauthenticated.response.statusCode).isEqualTo(HttpStatus.UNAUTHORIZED)
        assertThat(body(unauthenticated)["code"].asString()).isEqualTo("SESSION_UNAVAILABLE")
        assertThat(body(unauthenticated)["requestId"].asString()).isEqualTo("req-1")

        val denied = exchange()
        ForbiddenAccessDeniedHandler(writer).handle(denied, AccessDeniedException("origin mismatch")).block()
        assertThat(denied.response.statusCode).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(body(denied)["code"].asString()).isEqualTo("FORBIDDEN")
        assertThat(rawBody(denied)).doesNotContain("origin mismatch")
    }

    private fun exchange(): MockServerWebExchange =
        MockServerWebExchange.from(MockServerHttpRequest.get("/api/v1/me")).also {
            it.attributes[RequestIdFilter.REQUEST_ID_ATTRIBUTE] = "req-1"
        }

    private fun rawBody(exchange: MockServerWebExchange): String =
        exchange.response.bodyAsString
            .block()
            .orEmpty()

    private fun body(exchange: MockServerWebExchange): JsonNode = jsonMapper.readTree(rawBody(exchange))
}
