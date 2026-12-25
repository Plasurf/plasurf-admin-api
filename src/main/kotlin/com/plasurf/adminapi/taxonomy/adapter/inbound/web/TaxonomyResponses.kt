package com.plasurf.adminapi.taxonomy.adapter.inbound.web

import com.plasurf.adminapi.taxonomy.application.port.inbound.PlaceCategoryResult
import com.plasurf.adminapi.taxonomy.application.port.inbound.PlaceLabelResult

/** OpenAPI: AdminCategory. 목록 항목과 등록·수정 응답이 같은 모양이다. */
data class PlaceCategoryResponse(
    val code: String,
    val name: String,
    val description: String?,
    val active: Boolean,
    val sortOrder: Int,
    val iconCode: String,
    val placeCount: Long,
    val primaryPlaceCount: Long,
) {
    companion object {
        fun from(result: PlaceCategoryResult) =
            PlaceCategoryResponse(
                code = result.code,
                name = result.name,
                description = result.description,
                active = result.active,
                sortOrder = result.sortOrder,
                iconCode = result.iconCode,
                placeCount = result.placeCount,
                primaryPlaceCount = result.primaryPlaceCount,
            )
    }
}

/**
 * OpenAPI: AdminLabel. 목록 항목과 등록·수정 응답이 같은 모양이다.
 *
 * CONTRACT-GAP(#75): 계약의 `type`은 늘 값이 있지만 DB는 아직 `NULL`을 허용한다(plasurf-infra V11). 타입을 지정하지 않은 기존 레이블은
 * 관리자가 목록에서 찾아 지정할 수 있게 `null`로 보낸다. 필수 제약이 생기면 이 처리를 지운다.
 */
data class PlaceLabelResponse(
    val code: String,
    val name: String,
    val description: String?,
    val type: String?,
    val active: Boolean,
    val placeCount: Long,
) {
    companion object {
        fun from(result: PlaceLabelResult) =
            PlaceLabelResponse(
                code = result.code,
                name = result.name,
                description = result.description,
                type = result.type,
                active = result.active,
                placeCount = result.placeCount,
            )
    }
}
