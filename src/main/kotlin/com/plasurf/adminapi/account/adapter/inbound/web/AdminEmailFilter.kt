package com.plasurf.adminapi.account.adapter.inbound.web

import jakarta.validation.constraints.Email

/**
 * 관리자 목록의 `email` 쿼리 형식 검사에만 쓴다. OpenAPI: `GET /admins` 파라미터 `email`(`format: email`).
 * plasurf-api `LoginRequest`와 같은 `@Email` 기준이다.
 */
internal class AdminEmailFilter(
    @field:Email
    val email: String?,
)
