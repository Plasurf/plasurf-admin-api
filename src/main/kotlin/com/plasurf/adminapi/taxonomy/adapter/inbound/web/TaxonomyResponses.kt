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

/** OpenAPI: AdminLabel. 목록 항목과 등록·수정 응답이 같은 모양이다. */
data class PlaceLabelResponse(
    val code: String,
    val name: String,
    val description: String?,
    val type: String,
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
