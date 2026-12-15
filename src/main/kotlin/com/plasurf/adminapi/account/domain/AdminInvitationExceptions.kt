package com.plasurf.adminapi.account.domain

import com.plasurf.adminapi.shared.error.DomainException
import com.plasurf.adminapi.shared.error.ErrorKind
import com.plasurf.adminapi.shared.error.FieldError

/**
 * 초대 요청의 역할이 비었거나 부여할 수 없다: `400 ADMIN_INVALID`와 `roleCodes` 필드 오류.
 * 근거: plasurf-docs design/api/admin.md "관리자 초대"
 */
class AdminInvalidException(
    fieldErrors: List<FieldError>,
) : DomainException(
        kind = ErrorKind.INVALID,
        code = "ADMIN_INVALID",
        clientMessage = "부여할 역할을 확인해 주세요.",
        fieldErrors = fieldErrors,
    )

/**
 * 이미 사용 중인 관리자 이메일: `409 ADMIN_EMAIL_IN_USE`. 추가 발송이나 역할 변경 없이 기존 계정을 유지한다.
 * 근거: plasurf-docs design/api/admin.md "관리자 초대"
 */
class AdminEmailInUseException :
    DomainException(
        kind = ErrorKind.CONFLICT,
        code = "ADMIN_EMAIL_IN_USE",
        clientMessage = "이미 등록된 관리자 이메일입니다.",
    )

/**
 * 초대 상태가 아닌 계정에 초대 링크를 재발급하려 했다: `409`.
 * CONTRACT-GAP(#59): 계약이 `409`만 정하고 `code`가 없어 임시로 `ADMIN_NOT_INVITED`다.
 */
class AdminNotInvitedException :
    DomainException(
        kind = ErrorKind.CONFLICT,
        code = "ADMIN_NOT_INVITED",
        clientMessage = "이미 활성화된 관리자에게는 초대 링크를 보낼 수 없습니다.",
    )
