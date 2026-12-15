package com.plasurf.adminapi.account.domain

import com.plasurf.adminapi.shared.auth.AdminPermission
import com.plasurf.adminapi.shared.auth.AdminPermissionDeniedException
import com.plasurf.adminapi.shared.auth.AdminRole
import java.util.UUID

enum class RoleChange {
    GRANT,
    REVOKE,
}

/**
 * 관리자 역할 부여·해제 범위. 근거: plasurf-docs policies/product-policy.md "관리자 계정과 역할"
 *
 * - 일반 관리자 기능에서 OWNER는 부여·해제하지 않는다.
 * - OWNER는 자신을 포함한 관리자에게 SUPERADMIN을 부여·해제한다.
 * - SUPERADMIN은 다른 SUPERADMIN의 역할을 부여·해제한다. OWNER 역할 보유 계정은 대상에서 제외하고 그 계정의 다른 역할도 바꾸지 않는다.
 *
 * 역할은 같은 트랜잭션에서 잠근 뒤 새로 읽은 현재 활성 역할이어야 한다.
 */
object AdminRoleChangeRules {
    /** 바꿀 수 없으면 [AdminPermissionDeniedException](`403 FORBIDDEN`)이다. 어떤 규칙에 걸렸는지는 응답에 쓰지 않는다. */
    fun requireAllowed(
        actorId: UUID,
        actorRoles: Set<AdminRole>,
        targetId: UUID,
        targetRoles: Set<AdminRole>,
        role: AdminRole,
        change: RoleChange,
    ) {
        if (!AdminPermission.MANAGE_ADMINS.isGrantedTo(actorRoles)) throw AdminPermissionDeniedException()
        if (role == AdminRole.OWNER) throw AdminPermissionDeniedException()
        if (AdminRole.OWNER in actorRoles) return
        if (AdminRole.OWNER in targetRoles) throw AdminPermissionDeniedException()
        // CONTRACT-GAP(#41): OWNER가 아닌 SUPERADMIN이 자기 SUPERADMIN을 해제할 수 있는지 계약이 모호하다.
        // 정책 표의 "다른 SUPERADMIN"을 따라 막는다. 되돌릴 수 없는 권한 상실을 막는 보수적 선택이다.
        if (change == RoleChange.REVOKE && actorId == targetId) throw AdminPermissionDeniedException()
    }

    /** 해제 뒤 남는 역할로 관리자 초대를 할 수 없게 되면, 그 관리자가 발급한 미사용 초대 링크를 폐기해야 한다. */
    fun losesInvitePermission(
        rolesBefore: Set<AdminRole>,
        revoked: AdminRole,
    ): Boolean =
        AdminPermission.MANAGE_ADMINS.isGrantedTo(rolesBefore) &&
            !AdminPermission.MANAGE_ADMINS.isGrantedTo(rolesBefore - revoked)
}
