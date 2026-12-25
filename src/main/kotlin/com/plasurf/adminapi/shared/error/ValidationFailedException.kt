package com.plasurf.adminapi.shared.error

/**
 * 요청 형식이 틀렸다: `400 VALIDATION_FAILED`. 필수 값 누락, 타입·형식 오류, 저장할 수 없는 문자처럼 기능별 오류 코드가 없는 입력 오류에 쓴다.
 * 근거: plasurf-docs design/api/README.md "요청 형식과 필드 값 검증"
 *
 * 같은 절에 따라 `fieldErrors`를 보내지 않으므로 필드를 받지 않는다. 필드별 코드가 있는 값 오류는 기능의 예외를 쓴다.
 */
class ValidationFailedException : DomainException(ErrorKind.INVALID, CODE, MESSAGE) {
    companion object {
        const val CODE = "VALIDATION_FAILED"
        const val MESSAGE = "입력값을 확인해 주세요."
    }
}
