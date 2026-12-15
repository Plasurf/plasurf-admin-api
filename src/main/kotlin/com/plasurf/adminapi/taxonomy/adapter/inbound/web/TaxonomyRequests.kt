package com.plasurf.adminapi.taxonomy.adapter.inbound.web

import tools.jackson.databind.JsonNode

// 필드를 JsonNode로 받는다. 계약이 필드마다 오류를 다르게 정해서다. 본문 code가 없거나 문자열이 아니면 VALIDATION_FAILED에
// code 필드 오류, 형식이 틀리면 TAXONOMY_INVALID, iconCode는 생략·타입·값 모두 TAXONOMY_INVALID다
// (plasurf-docs design/api/admin.md "분류 코드 형식과 오류", "카테고리 아이콘 코드"). 타입이 있는 필드로 받으면 타입 오류가
// 프레임워크 단계의 fieldErrors 없는 400이 되고, 숫자 필드는 Jackson이 "1"이나 1.5를 정수로 바꿔 받는다.
// 생략한 필드는 Kotlin null, 값이 null인 필드는 NullNode로 들어와 부분 갱신의 생략과 null을 구분한다.
// 해석과 검사는 TaxonomyInput이 한다.

/** OpenAPI: AdminCategoryCreate */
data class CreatePlaceCategoryRequest(
    val code: JsonNode?,
    val name: JsonNode?,
    val iconCode: JsonNode?,
    val sortOrder: JsonNode?,
    val active: JsonNode?,
)

/** OpenAPI: AdminCategoryUpdate */
data class UpdatePlaceCategoryRequest(
    val name: JsonNode?,
    val iconCode: JsonNode?,
    val sortOrder: JsonNode?,
    val active: JsonNode?,
)

/** OpenAPI: AdminLabelCreate */
data class CreatePlaceLabelRequest(
    val code: JsonNode?,
    val name: JsonNode?,
    val active: JsonNode?,
)

/** OpenAPI: AdminLabelUpdate */
data class UpdatePlaceLabelRequest(
    val name: JsonNode?,
    val active: JsonNode?,
)
