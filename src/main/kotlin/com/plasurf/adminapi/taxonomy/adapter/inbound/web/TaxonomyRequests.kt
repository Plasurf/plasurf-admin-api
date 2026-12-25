package com.plasurf.adminapi.taxonomy.adapter.inbound.web

import tools.jackson.databind.JsonNode

// 필드를 JsonNode로 받는다. 생략한 필드는 Kotlin null, 값이 null인 필드는 NullNode로 들어와 부분 갱신의 생략(유지)과
// null(설명은 비우기, 나머지는 VALIDATION_FAILED)을 구분한다. 타입이 있는 필드로 받으면 둘이 같아지고, Jackson이 "1"이나 1.5를 정수로 바꿔 받는다.
// 해석과 검사는 TaxonomyInput이 한다.

/** OpenAPI: AdminCategoryCreate */
data class CreatePlaceCategoryRequest(
    val code: JsonNode?,
    val name: JsonNode?,
    val description: JsonNode?,
    val iconCode: JsonNode?,
    val sortOrder: JsonNode?,
    val active: JsonNode?,
)

/** OpenAPI: AdminCategoryUpdate */
data class UpdatePlaceCategoryRequest(
    val name: JsonNode?,
    val description: JsonNode?,
    val iconCode: JsonNode?,
    val sortOrder: JsonNode?,
    val active: JsonNode?,
)

/** OpenAPI: AdminLabelCreate */
data class CreatePlaceLabelRequest(
    val code: JsonNode?,
    val name: JsonNode?,
    val description: JsonNode?,
    val type: JsonNode?,
    val active: JsonNode?,
)

/** OpenAPI: AdminLabelUpdate */
data class UpdatePlaceLabelRequest(
    val name: JsonNode?,
    val description: JsonNode?,
    val type: JsonNode?,
    val active: JsonNode?,
)
