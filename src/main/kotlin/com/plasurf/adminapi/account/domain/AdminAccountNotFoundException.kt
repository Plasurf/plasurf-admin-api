package com.plasurf.adminapi.account.domain

import com.plasurf.adminapi.shared.error.DomainException
import com.plasurf.adminapi.shared.error.ErrorKind

/** 대상 관리자 계정이 없다: `404 NOT_FOUND`. 근거: plasurf-docs design/api/admin.md "관리자 계정 상세 조회", "관리자 역할 이력 조회" */
class AdminAccountNotFoundException :
    DomainException(
        kind = ErrorKind.NOT_FOUND,
        code = "NOT_FOUND",
        // shared/error/web의 CommonError.NOT_FOUND와 같은 문구다.
        clientMessage = "요청한 대상을 찾을 수 없습니다.",
    )
