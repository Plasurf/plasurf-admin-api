package com.plasurf.adminapi.taxonomy.domain

import java.util.UUID

/**
 * 저장된 카테고리 한 건. 근거: plasurf-docs design/data-model.md `place_categories`
 *
 * @property iconCode 저장된 값 그대로다. 응답은 "카테고리에 저장한 값"을 돌려준다(design/api/admin.md "카테고리 목록 조회").
 */
data class PlaceCategory(
    val id: UUID,
    val code: String,
    val name: String,
    val iconCode: String,
    val sortOrder: Int,
    val active: Boolean,
)

/** 저장된 레이블 한 건. 근거: plasurf-docs design/data-model.md `place_labels` */
data class PlaceLabel(
    val id: UUID,
    val code: String,
    val name: String,
    val active: Boolean,
)

/**
 * 분류를 쓰는 장소 수. 근거: plasurf-docs design/api/admin.md "분류 사용 장소 수"
 *
 * @property placeCount 분류가 부여된 고유 장소 수. 폐업·휴업 장소도 센다
 * @property primaryPlaceCount 그중 이 카테고리를 대표로 쓰는 장소 수. 레이블은 늘 `0`이다
 */
data class TaxonomyUsage(
    val placeCount: Long,
    val primaryPlaceCount: Long,
) {
    companion object {
        val NONE = TaxonomyUsage(0, 0)
    }
}
