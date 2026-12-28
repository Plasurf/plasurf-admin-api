package com.plasurf.adminapi.place.domain

import com.plasurf.adminapi.shared.error.DomainException
import com.plasurf.adminapi.shared.error.ErrorKind
import com.plasurf.adminapi.shared.error.FieldError

/** 받지 않는 이미지 형식이나 크기다: `400 IMAGE_INVALID`. 근거: plasurf-docs design/api/README.md "이미지 업로드 공통 규약" */
class ImageInvalidException(
    fieldErrors: List<FieldError>,
) : DomainException(
        kind = ErrorKind.INVALID,
        code = "IMAGE_INVALID",
        clientMessage = "올릴 수 없는 이미지입니다. 파일 형식과 크기를 확인해 주세요.",
        fieldErrors = fieldErrors,
    )

/** 업로드가 없거나 다른 관리자가 시작했다: `404 NOT_FOUND`. 근거: plasurf-docs design/api/admin.md "공용 장소 사진 처리 상태 조회" */
class PlacePhotoUploadNotFoundException :
    DomainException(
        kind = ErrorKind.NOT_FOUND,
        code = "NOT_FOUND",
        // shared/error/web의 CommonError.NOT_FOUND와 같은 문구다.
        clientMessage = "요청한 대상을 찾을 수 없습니다.",
    )
