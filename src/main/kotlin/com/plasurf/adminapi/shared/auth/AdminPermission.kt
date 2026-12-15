package com.plasurf.adminapi.shared.auth

import com.plasurf.adminapi.shared.error.DomainException
import com.plasurf.adminapi.shared.error.ErrorKind

/**
 * 유스케이스가 요구하는 관리자 권한. 정책의 역할 표를 그대로 옮겼다.
 * 근거: plasurf-docs policies/product-policy.md "관리자 계정과 역할"
 *
 * 대상에 따라 달라지는 규칙(OWNER 계정은 SUPERADMIN이 바꿀 수 없음, OWNER 부여·해제 금지 등)은 여기서 다루지 않고
 * 해당 유스케이스가 대상까지 보고 판정한다.
 */
enum class AdminPermission(
    private val grantedTo: Set<AdminRole>,
) {
    /** 관리자 목록·상세·역할 이력 조회, 초대, 역할 부여·해제. OWNER와 SUPERADMIN 모두 가진다. */
    MANAGE_ADMINS(setOf(AdminRole.OWNER, AdminRole.SUPERADMIN)),

    /** 장소·카테고리·레이블 관리, 신고·증빙 열람, 노출 제한·해제, 홈 운영 요약. OWNER만 가진 관리자는 SUPERADMIN이 더 필요하다. */
    OPERATE(setOf(AdminRole.SUPERADMIN)),
    ;

    fun isGrantedTo(roles: Set<AdminRole>): Boolean = roles.any { it in grantedTo }
}

/**
 * 현재 역할로 할 수 없는 요청: `403 FORBIDDEN`. 어떤 역할이 필요한지는 응답에 쓰지 않는다.
 * 근거: plasurf-docs design/api/README.md "오류와 재시도"
 */
class AdminPermissionDeniedException :
    DomainException(
        kind = ErrorKind.FORBIDDEN,
        code = "FORBIDDEN",
        // shared/error/web의 CommonError.FORBIDDEN과 같은 문구다.
        clientMessage = "요청을 처리할 수 없습니다.",
    )
