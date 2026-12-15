package com.plasurf.adminapi.shared.auth

/**
 * 관리자 역할. 소유는 auth다. `account`의 역할 관리 규칙처럼 다른 도메인의 `domain` 계층도 쓰므로 `shared/auth`에 둔다.
 * 근거: plasurf-docs design/data-model.md `admin_roles`, design/api/openapi/admin/authentication.yaml `AdminSessionView.admin.roleCodes`
 */
enum class AdminRole {
    OWNER,
    SUPERADMIN,
}
