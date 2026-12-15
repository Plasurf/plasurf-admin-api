package com.plasurf.adminapi.shared.error

import java.time.Duration

/**
 * API가 클라이언트에 알리는 업무 규칙 위반.
 *
 * 도메인은 어떤 종류의 실패인지와 어떤 계약 오류 코드인지만 정한다. HTTP 상태는 `shared/error/web`의 공통 처리기가 [kind]로 정한다.
 * 도메인에 HTTP를 들이지 않으려고 상태 코드를 담지 않았다 (docs/conventions.md "오류 응답", REVIEW.md R-03).
 *
 * @property code plasurf-docs에 정의된 오류 코드. 예: `MODERATION_CONFLICT`
 * @property clientMessage 클라이언트에 보여 줄 고정 문구. 내부 원인, 자격 증명, 토큰, 이메일 주소, 신고 증빙 원문을
 *   넣지 않는다 (REVIEW.md R-08).
 * @property fieldErrors 계약에 정의된 필드별 코드. 예: `reason` · `TOO_LONG`
 * @property details 계약이 이 오류에 정한 부가 값. 예: `affectedPlaceCount`
 * @property retryAfter 다시 시도할 수 있는 때. [ErrorKind.RATE_LIMITED]에서 `Retry-After`로 보낸다.
 */
open class DomainException(
    val kind: ErrorKind,
    val code: String,
    val clientMessage: String,
    val fieldErrors: List<FieldError> = emptyList(),
    val details: Map<String, Any?> = emptyMap(),
    val retryAfter: Duration? = null,
    cause: Throwable? = null,
) : RuntimeException(code, cause)

/** 전송 방식과 관계없는 실패의 종류. */
enum class ErrorKind {
    /** 입력이 형식이나 업무 규칙을 어김. */
    INVALID,

    /** 유효한 관리자 세션이 없음. */
    UNAUTHENTICATED,

    /** 현재 역할이나 요청 출처로는 할 수 없는 동작. */
    FORBIDDEN,

    /** 대상이 없거나 존재를 알려 주면 안 됨. */
    NOT_FOUND,

    /** 요청이 현재 상태와 충돌함. 예: 오래된 버전으로 수정 */
    CONFLICT,

    /** 시도가 너무 많음. [DomainException.retryAfter] 참고 */
    RATE_LIMITED,

    /** 필요한 의존 서비스를 잠시 쓸 수 없음. */
    UNAVAILABLE,
}

/** 입력 필드 하나에 대한 계약 정의 오류 코드. */
data class FieldError(
    val field: String,
    val code: String,
)
