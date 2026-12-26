package com.plasurf.adminapi.place.domain

import com.plasurf.adminapi.shared.error.DomainException
import com.plasurf.adminapi.shared.error.ErrorKind
import com.plasurf.adminapi.shared.error.FieldError

/** 장소 값이 규칙을 어겼다: `400 PLACE_INVALID`. 근거: plasurf-docs design/api/admin.md "장소 등록·수정 입력과 응답" */
class PlaceInvalidException(
    fieldErrors: List<FieldError>,
) : DomainException(
        kind = ErrorKind.INVALID,
        code = "PLACE_INVALID",
        clientMessage = "장소 입력값을 확인해 주세요.",
        fieldErrors = fieldErrors,
    )

/** 편집을 시작한 뒤 장소가 수정됐다: `409 PLACE_VERSION_CONFLICT`. 근거: plasurf-docs design/api/admin.md "공용 장소 수정" */
class PlaceVersionConflictException :
    DomainException(
        kind = ErrorKind.CONFLICT,
        code = "PLACE_VERSION_CONFLICT",
        clientMessage = "다른 관리자가 장소를 먼저 수정했습니다. 최신 내용을 확인한 뒤 다시 시도해 주세요.",
    )

/** 준비되지 않았거나 소비·만료된 사진 업로드다: `409 PLACE_PHOTO_UPLOAD_UNAVAILABLE`. 근거: 같은 문서 "장소 등록·수정 입력과 응답" */
class PlacePhotoUploadUnavailableException :
    DomainException(
        kind = ErrorKind.CONFLICT,
        code = "PLACE_PHOTO_UPLOAD_UNAVAILABLE",
        clientMessage = "사용할 수 없는 사진이 있습니다. 사진을 다시 올려 주세요.",
    )
