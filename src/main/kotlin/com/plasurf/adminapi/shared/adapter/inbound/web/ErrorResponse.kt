package com.plasurf.adminapi.shared.adapter.inbound.web

import com.fasterxml.jackson.annotation.JsonInclude

/**
 * 모든 API 오류의 본문.
 *
 * OpenAPI: common.yaml `Error`. `requestId`는 같은 응답의 `X-Request-Id` 헤더와 같다.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class ErrorResponse(
    val code: String,
    val message: String,
    val requestId: String,
    val fieldErrors: List<FieldErrorView>? = null,
    val details: Map<String, Any?>? = null,
)

/** OpenAPI: common.yaml `Error.fieldErrors[]` (인라인 정의) */
data class FieldErrorView(
    val field: String,
    val code: String,
)
