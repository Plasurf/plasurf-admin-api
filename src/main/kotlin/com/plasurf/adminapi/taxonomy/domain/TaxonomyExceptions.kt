package com.plasurf.adminapi.taxonomy.domain

import com.plasurf.adminapi.shared.error.DomainException
import com.plasurf.adminapi.shared.error.ErrorKind
import com.plasurf.adminapi.shared.error.FieldError

/**
 * 본문의 분류 코드·이름·설명·카테고리 아이콘·레이블 타입 값이 규칙을 어겼다: `400 TAXONOMY_INVALID`.
 * 근거: plasurf-docs design/api/admin.md "분류 이름과 활성 여부", "분류 코드 형식과 오류", "카테고리 아이콘 코드",
 * "분류 설명과 레이블 타입"
 */
class TaxonomyInvalidException(
    fieldErrors: List<FieldError>,
) : DomainException(
        kind = ErrorKind.INVALID,
        code = "TAXONOMY_INVALID",
        clientMessage = "분류 입력값을 확인해 주세요.",
        fieldErrors = fieldErrors,
    )

/** 같은 분류 목록에 같은 코드가 있다(비활성 항목 포함): `409 CODE_DUPLICATE`, `code` · `DUPLICATE`. */
class TaxonomyCodeDuplicateException :
    DomainException(
        kind = ErrorKind.CONFLICT,
        code = "CODE_DUPLICATE",
        clientMessage = "이미 등록된 코드입니다.",
        fieldErrors = listOf(FieldError("code", "DUPLICATE")),
    )

/** 형식은 맞지만 등록된 카테고리·레이블이 없다: `404 NOT_FOUND`. */
class TaxonomyNotFoundException :
    DomainException(
        kind = ErrorKind.NOT_FOUND,
        code = "NOT_FOUND",
        // shared/error/web의 CommonError.NOT_FOUND와 같은 문구다.
        clientMessage = "요청한 대상을 찾을 수 없습니다.",
    )

/**
 * 대표 카테고리로 쓰는 장소가 남아 비활성화할 수 없다: `409 CATEGORY_STILL_PRIMARY`, `details.affectedPlaceCount`.
 * 근거: plasurf-docs design/api/admin.md "카테고리 수정"
 *
 * @param affectedPlaceCount 이 카테고리를 대표로 쓰는 장소 수. 1 이상
 */
class CategoryStillPrimaryException(
    affectedPlaceCount: Long,
) : DomainException(
        kind = ErrorKind.CONFLICT,
        code = "CATEGORY_STILL_PRIMARY",
        clientMessage = "대표 카테고리로 쓰는 장소가 있어 비활성화할 수 없습니다. 대체 대표를 지정한 뒤 다시 시도해 주세요.",
        details = mapOf("affectedPlaceCount" to affectedPlaceCount),
    )
