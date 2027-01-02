package com.plasurf.adminapi.shared.error.web

import com.plasurf.adminapi.shared.error.ServiceUnavailableException
import com.plasurf.adminapi.shared.error.ValidationFailedException
import org.springframework.http.HttpStatus

/**
 * 기능별 [com.plasurf.adminapi.shared.error.DomainException]이 없을 때 공통 처리기가 보내는 오류 코드.
 *
 * 문구는 서버가 정하는 표시 문구이고(plasurf-docs design/api/README.md "오류와 재시도") 내부 원인을 설명하지 않는다.
 * plasurf-api와 같이 "~습니다"로 쓴다.
 */
enum class CommonError(
    val status: HttpStatus,
    val code: String,
    val message: String,
) {
    // plasurf-docs design/api/README.md "오류와 재시도", openapi/common.yaml InvalidRequest.
    // JSON 해석 실패·필수 값 누락·타입 불일치는 fieldErrors를 생략한다(같은 절). 필드 코드는 기능 검증에서만 보낸다.
    VALIDATION_FAILED(HttpStatus.BAD_REQUEST, ValidationFailedException.CODE, ValidationFailedException.MESSAGE),

    // plasurf-docs design/api/admin.md "관리자 세션 응답 형식", openapi/admin/components.yaml AdminSessionUnavailable.
    SESSION_UNAVAILABLE(HttpStatus.UNAUTHORIZED, "SESSION_UNAVAILABLE", "관리자 로그인 정보를 확인할 수 없습니다. 다시 로그인해 주세요."),

    // 상태별 공통 코드: plasurf-docs design/api/README.md "오류와 재시도", openapi/common.yaml Forbidden·NotFound·ApiError.
    // 기능별 코드가 정해진 상태(예: 404 LINK_INVALID)는 DomainException으로 그 값을 쓴다. 405는 Allow 헤더가 필수다.
    FORBIDDEN(HttpStatus.FORBIDDEN, "FORBIDDEN", "요청을 처리할 수 없습니다."),
    NOT_FOUND(HttpStatus.NOT_FOUND, "NOT_FOUND", "요청한 대상을 찾을 수 없습니다."),
    METHOD_NOT_ALLOWED(HttpStatus.METHOD_NOT_ALLOWED, "METHOD_NOT_ALLOWED", "지원하지 않는 요청 방식입니다."),
    NOT_ACCEPTABLE(HttpStatus.NOT_ACCEPTABLE, "NOT_ACCEPTABLE", "지원하지 않는 응답 형식입니다."),
    UNSUPPORTED_MEDIA_TYPE(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_MEDIA_TYPE", "지원하지 않는 요청 형식입니다."),
    SERVICE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, ServiceUnavailableException.CODE, ServiceUnavailableException.MESSAGE),
    INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "일시적인 오류가 발생했습니다. 잠시 후 다시 시도해 주세요."),
    ;

    companion object {
        /** 프레임워크가 알린 상태에 맞는 공통 오류. 모르는 4xx는 [VALIDATION_FAILED], 5xx는 [INTERNAL_ERROR]로 보낸다. */
        fun forStatus(status: Int): CommonError =
            entries.firstOrNull { it.status.value() == status }
                ?: if (status in 400..499) VALIDATION_FAILED else INTERNAL_ERROR
    }
}
