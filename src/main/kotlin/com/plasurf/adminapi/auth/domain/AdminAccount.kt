package com.plasurf.adminapi.auth.domain

import java.util.UUID

/** 세션 확인에 필요한 관리자 계정 정보. 역할은 지금 부여된 것(해제되지 않은 것)만 담는다. */
data class AdminAccount(
    val id: UUID,
    val email: String,
    val status: AdminAccountStatus,
    val roles: Set<AdminRole>,
) {
    // 기본 toString은 이메일을 찍는다. 예외나 로그로 새지 않게 뺀다 (docs/conventions.md "로그").
    override fun toString(): String = "AdminAccount(id=$id, status=$status, roles=$roles)"
}

/** plasurf-docs design/data-model.md `admin_accounts.status` */
enum class AdminAccountStatus {
    INVITED,
    ACTIVE,
}

/** plasurf-docs design/data-model.md `admin_roles`, design/api/openapi/admin/authentication.yaml `AdminSessionView.admin.roleCodes` */
enum class AdminRole {
    OWNER,
    SUPERADMIN,
}
