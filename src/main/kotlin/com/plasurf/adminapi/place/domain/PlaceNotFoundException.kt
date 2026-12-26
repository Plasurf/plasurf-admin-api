package com.plasurf.adminapi.place.domain

import com.plasurf.adminapi.shared.error.DomainException
import com.plasurf.adminapi.shared.error.ErrorKind

/** 장소가 없다: `404 NOT_FOUND`. 근거: plasurf-docs design/api/admin.md "관리용 장소 상세 조회" */
class PlaceNotFoundException :
    DomainException(
        kind = ErrorKind.NOT_FOUND,
        code = "NOT_FOUND",
        // shared/error/web의 CommonError.NOT_FOUND와 같은 문구다.
        clientMessage = "요청한 대상을 찾을 수 없습니다.",
    )
