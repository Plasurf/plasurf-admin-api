package com.plasurf.adminapi.shared.adapter.inbound.web

import com.fasterxml.jackson.annotation.JsonInclude

/**
 * Error body for every API error.
 *
 * OpenAPI: common.yaml `Error`. `requestId` equals the `X-Request-Id` header of the same response.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class ErrorResponse(
    val code: String,
    val message: String,
    val requestId: String,
    val fieldErrors: List<FieldErrorView>? = null,
    val details: Map<String, Any?>? = null,
)

/** OpenAPI: common.yaml `Error.fieldErrors[]` (inline). */
data class FieldErrorView(
    val field: String,
    val code: String,
)
