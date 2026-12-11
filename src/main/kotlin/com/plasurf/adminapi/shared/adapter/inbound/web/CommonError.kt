package com.plasurf.adminapi.shared.adapter.inbound.web

import org.springframework.http.HttpStatus

/**
 * Error codes the shared handler sends when no feature-specific [com.plasurf.adminapi.shared.domain.DomainException] applies.
 *
 * Messages are display text chosen by the server (plasurf-docs design/api/README.md "오류와 재시도") and never
 * describe internal causes. They end with "~습니다" like plasurf-api.
 */
enum class CommonError(
    val status: HttpStatus,
    val code: String,
    val message: String,
) {
    // plasurf-docs design/api/README.md "오류와 재시도", openapi/common.yaml InvalidRequest.
    // Framework-level input errors carry no fieldErrors, as in plasurf-api; field codes come from feature validation.
    VALIDATION_FAILED(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "입력값을 확인해 주세요."),

    // plasurf-docs design/api/admin.md "관리자 세션 응답 형식", openapi/admin/components.yaml AdminSessionUnavailable.
    SESSION_UNAVAILABLE(HttpStatus.UNAUTHORIZED, "SESSION_UNAVAILABLE", "관리자 로그인 정보를 확인할 수 없습니다. 다시 로그인해 주세요."),

    // CONTRACT-GAP(#3): the contract defines no code for these statuses. Named after the HTTP status as in plasurf-api.
    FORBIDDEN(HttpStatus.FORBIDDEN, "FORBIDDEN", "요청을 처리할 수 없습니다."),
    NOT_FOUND(HttpStatus.NOT_FOUND, "NOT_FOUND", "요청한 대상을 찾을 수 없습니다."),
    METHOD_NOT_ALLOWED(HttpStatus.METHOD_NOT_ALLOWED, "METHOD_NOT_ALLOWED", "지원하지 않는 요청 방식입니다."),
    NOT_ACCEPTABLE(HttpStatus.NOT_ACCEPTABLE, "NOT_ACCEPTABLE", "지원하지 않는 응답 형식입니다."),
    UNSUPPORTED_MEDIA_TYPE(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_MEDIA_TYPE", "지원하지 않는 요청 형식입니다."),
    SERVICE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "SERVICE_UNAVAILABLE", "일시적으로 요청을 처리할 수 없습니다. 잠시 후 다시 시도해 주세요."),
    INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "일시적인 오류가 발생했습니다. 잠시 후 다시 시도해 주세요."),
    ;

    companion object {
        /** The shared error for a framework-reported status. Unknown 4xx fall back to [VALIDATION_FAILED], 5xx to [INTERNAL_ERROR]. */
        fun forStatus(status: Int): CommonError =
            entries.firstOrNull { it.status.value() == status }
                ?: if (status in 400..499) VALIDATION_FAILED else INTERNAL_ERROR
    }
}
