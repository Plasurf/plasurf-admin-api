package com.plasurf.adminapi.auth.domain

import com.plasurf.adminapi.shared.domain.DomainException
import com.plasurf.adminapi.shared.domain.ErrorKind

/**
 * 로그인 실패. 틀린 비밀번호, 등록되지 않은 이메일, `ACTIVE`가 아닌 계정을 구분하지 않는다.
 * 근거: plasurf-docs design/authentication.md "로그인 실패 제한"
 */
class InvalidCredentialsException :
    DomainException(
        kind = ErrorKind.UNAUTHENTICATED,
        code = "INVALID_CREDENTIALS",
        // 문구는 계약에 없어 plasurf-api ErrorCode.INVALID_CREDENTIALS와 같게 했다.
        clientMessage = "이메일 또는 비밀번호가 올바르지 않습니다.",
    )
