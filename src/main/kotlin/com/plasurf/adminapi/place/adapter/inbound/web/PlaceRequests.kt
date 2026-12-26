package com.plasurf.adminapi.place.adapter.inbound.web

import tools.jackson.databind.JsonNode

// 필드를 JsonNode로 받는다. 생략한 필드는 Kotlin null, 값이 null인 필드는 NullNode로 들어와 생략(유지)과 null(비우기)을 구분한다.
// 해석과 검사는 PlaceInput이 한다.

/** OpenAPI: AdminPlaceCreate */
data class CreatePlaceRequest(
    override val name: JsonNode?,
    override val description: JsonNode?,
    override val position: JsonNode?,
    override val categoryCodes: JsonNode?,
    override val primaryCategoryCode: JsonNode?,
    override val roadAddress: JsonNode?,
    override val lotAddress: JsonNode?,
    override val locationDetail: JsonNode?,
    override val labelCodes: JsonNode?,
    override val businessStatus: JsonNode?,
    override val businessStatusSource: JsonNode?,
    override val businessStatusVerifiedAt: JsonNode?,
    override val openedOn: JsonNode?,
    override val openingSource: JsonNode?,
    val photos: JsonNode?,
) : PlaceFieldsRequest

/** OpenAPI: AdminPlaceUpdate */
data class UpdatePlaceRequest(
    val expectedVersion: JsonNode?,
    override val name: JsonNode?,
    override val description: JsonNode?,
    override val position: JsonNode?,
    override val categoryCodes: JsonNode?,
    override val primaryCategoryCode: JsonNode?,
    override val roadAddress: JsonNode?,
    override val lotAddress: JsonNode?,
    override val locationDetail: JsonNode?,
    override val labelCodes: JsonNode?,
    override val businessStatus: JsonNode?,
    override val businessStatusSource: JsonNode?,
    override val businessStatusVerifiedAt: JsonNode?,
    override val openedOn: JsonNode?,
    override val openingSource: JsonNode?,
    val photos: JsonNode?,
) : PlaceFieldsRequest

/** 등록과 수정이 같은 규칙으로 읽는 필드. */
interface PlaceFieldsRequest {
    val name: JsonNode?
    val description: JsonNode?
    val position: JsonNode?
    val categoryCodes: JsonNode?
    val primaryCategoryCode: JsonNode?
    val roadAddress: JsonNode?
    val lotAddress: JsonNode?
    val locationDetail: JsonNode?
    val labelCodes: JsonNode?
    val businessStatus: JsonNode?
    val businessStatusSource: JsonNode?
    val businessStatusVerifiedAt: JsonNode?
    val openedOn: JsonNode?
    val openingSource: JsonNode?
}
