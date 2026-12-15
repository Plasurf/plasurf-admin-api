package com.plasurf.adminapi.shared.auth

import com.plasurf.adminapi.shared.error.ErrorKind
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

// plasurf-docs policies/product-policy.md "관리자 계정과 역할", design/api/README.md "오류와 재시도"
class AdminPermissionTest {
    private fun admin(vararg roles: AdminRole) =
        AuthenticatedAdmin(UUID.randomUUID(), UUID.randomUUID(), "admin@example.com", roles.toSet(), Instant.EPOCH)

    @Test
    @DisplayName("관리자 관리 권한은 OWNER와 SUPERADMIN이 모두 가진다")
    fun manageAdminsIsGrantedToOwnerAndSuperadmin() {
        assertThat(AdminPermission.MANAGE_ADMINS.isGrantedTo(setOf(AdminRole.OWNER))).isTrue()
        assertThat(AdminPermission.MANAGE_ADMINS.isGrantedTo(setOf(AdminRole.SUPERADMIN))).isTrue()
    }

    @Test
    @DisplayName("운영 업무 권한은 SUPERADMIN만 가지며 OWNER만 가진 관리자는 가지지 않는다")
    fun operateIsGrantedOnlyToSuperadmin() {
        assertThat(AdminPermission.OPERATE.isGrantedTo(setOf(AdminRole.SUPERADMIN))).isTrue()
        assertThat(AdminPermission.OPERATE.isGrantedTo(setOf(AdminRole.OWNER))).isFalse()
        assertThat(AdminPermission.OPERATE.isGrantedTo(setOf(AdminRole.OWNER, AdminRole.SUPERADMIN))).isTrue()
    }

    @Test
    @DisplayName("역할이 하나도 없는 관리자는 어떤 권한도 없고 요구하면 403 FORBIDDEN이다")
    fun adminWithoutRolesIsDenied() {
        AdminPermission.entries.forEach { permission ->
            assertThatThrownBy { admin().requirePermission(permission) }
                .isInstanceOfSatisfying(AdminPermissionDeniedException::class.java) { denied ->
                    assertThat(denied.kind).isEqualTo(ErrorKind.FORBIDDEN)
                    assertThat(denied.code).isEqualTo("FORBIDDEN")
                }
        }
    }

    @Test
    @DisplayName("권한이 있으면 요구해도 예외 없이 지나간다")
    fun grantedPermissionPasses() {
        assertThatCode { admin(AdminRole.SUPERADMIN).requirePermission(AdminPermission.OPERATE) }.doesNotThrowAnyException()
        assertThatThrownBy { admin(AdminRole.OWNER).requirePermission(AdminPermission.OPERATE) }
            .isInstanceOf(AdminPermissionDeniedException::class.java)
    }
}
