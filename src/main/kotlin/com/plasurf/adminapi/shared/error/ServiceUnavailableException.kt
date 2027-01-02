package com.plasurf.adminapi.shared.error

/**
 * 필요한 의존 서비스를 잠시 쓸 수 없어 요청을 끝내지 못했다. 같은 요청을 다시 보내면 될 수 있다.
 * 근거: plasurf-docs design/api/README.md "오류와 재시도"
 *
 * @param cause 원인. 서버 로그에만 남고 응답에는 나가지 않는다.
 */
class ServiceUnavailableException(
    cause: Throwable,
) : DomainException(ErrorKind.UNAVAILABLE, CODE, MESSAGE, cause = cause) {
    companion object {
        const val CODE = "SERVICE_UNAVAILABLE"
        const val MESSAGE = "일시적으로 요청을 처리할 수 없습니다. 잠시 후 다시 시도해 주세요."
    }
}
