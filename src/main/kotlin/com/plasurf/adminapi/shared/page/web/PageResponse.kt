package com.plasurf.adminapi.shared.page.web

/**
 * OpenAPI: `*Page` (`{ items, nextCursor }`). 다음 페이지가 없으면 `nextCursor`는 `null`이다.
 * 근거: plasurf-docs design/api/README.md "페이지 조회"
 */
data class PageResponse<T>(
    val items: List<T>,
    val nextCursor: String?,
)
