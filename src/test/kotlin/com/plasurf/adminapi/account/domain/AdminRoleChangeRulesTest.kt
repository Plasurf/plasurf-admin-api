package com.plasurf.adminapi.account.domain

import com.plasurf.adminapi.shared.auth.AdminPermissionDeniedException
import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.shared.auth.AdminRole.OWNER
import com.plasurf.adminapi.shared.auth.AdminRole.SUPERADMIN
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.UUID

// plasurf-docs policies/product-policy.md "관리자 계정과 역할"의 역할 변경 범위. CONTRACT-GAP(#41)
class AdminRoleChangeRulesTest {
    private val actor = UUID.randomUUID()
    private val other = UUID.randomUUID()

    private fun allowed(
        actorRoles: Set<AdminRole>,
        targetId: UUID,
        targetRoles: Set<AdminRole>,
        change: RoleChange,
        role: AdminRole = SUPERADMIN,
    ): Boolean {
        val targetActual = if (targetId == actor) actorRoles else targetRoles
        return runCatching {
            AdminRoleChangeRules.requireAllowed(actor, actorRoles, targetId, targetActual, role, change)
        }.onFailure { assertThat(it).isInstanceOf(AdminPermissionDeniedException::class.java) }.isSuccess
    }

    @Test
    @DisplayName("OWNER는 자신을 포함한 누구에게나 SUPERADMIN을 부여·해제할 수 있다")
    fun ownerManagesSuperadminForAnyone() {
        RoleChange.entries.forEach { change ->
            assertThat(allowed(setOf(OWNER), actor, emptySet(), change)).isTrue()
            assertThat(allowed(setOf(OWNER, SUPERADMIN), actor, emptySet(), change)).isTrue()
            assertThat(allowed(setOf(OWNER), other, setOf(SUPERADMIN), change)).isTrue()
        }
    }

    @Test
    @DisplayName("SUPERADMIN은 OWNER가 아닌 다른 관리자의 SUPERADMIN을 부여·해제할 수 있다")
    fun superadminManagesOtherNonOwners() {
        RoleChange.entries.forEach { change ->
            assertThat(allowed(setOf(SUPERADMIN), other, emptySet(), change)).isTrue()
            assertThat(allowed(setOf(SUPERADMIN), other, setOf(SUPERADMIN), change)).isTrue()
        }
    }

    @Test
    @DisplayName("SUPERADMIN은 OWNER 계정의 역할을 바꿀 수 없다")
    fun superadminCannotChangeOwnerAccount() {
        RoleChange.entries.forEach { change ->
            assertThat(allowed(setOf(SUPERADMIN), other, setOf(OWNER), change)).isFalse()
            assertThat(allowed(setOf(SUPERADMIN), other, setOf(OWNER, SUPERADMIN), change)).isFalse()
        }
    }

    @Test
    @DisplayName("OWNER가 아닌 SUPERADMIN은 자기 SUPERADMIN을 해제할 수 없다 (#41 임시)")
    fun superadminCannotRevokeItself() {
        assertThat(allowed(setOf(SUPERADMIN), actor, emptySet(), RoleChange.REVOKE)).isFalse()
    }

    @Test
    @DisplayName("관리자 관리 권한이 없거나 OWNER 역할 자체를 바꾸려 하면 누구든 거절한다")
    fun rejectsWithoutPermissionOrForOwnerRole() {
        RoleChange.entries.forEach { change ->
            assertThat(allowed(emptySet(), other, emptySet(), change)).isFalse()
            assertThat(allowed(setOf(OWNER), other, emptySet(), change, role = OWNER)).isFalse()
            assertThat(allowed(setOf(OWNER), actor, emptySet(), change, role = OWNER)).isFalse()
        }
    }

    @Test
    @DisplayName("초대 권한은 해제 뒤 OWNER·SUPERADMIN이 하나도 남지 않을 때만 잃는다")
    fun losesInvitePermissionOnlyWhenNoManagingRoleLeft() {
        assertThat(AdminRoleChangeRules.losesInvitePermission(setOf(SUPERADMIN), SUPERADMIN)).isTrue()
        assertThat(AdminRoleChangeRules.losesInvitePermission(setOf(OWNER, SUPERADMIN), SUPERADMIN)).isFalse()
        assertThat(AdminRoleChangeRules.losesInvitePermission(emptySet(), SUPERADMIN)).isFalse()
        assertThat(AdminRoleChangeRules.losesInvitePermission(setOf(OWNER), SUPERADMIN)).isFalse()
    }

    @Test
    @DisplayName("거절은 403 FORBIDDEN 예외다")
    fun rejectionIsForbidden() {
        assertThatThrownBy {
            AdminRoleChangeRules.requireAllowed(actor, setOf(SUPERADMIN), other, setOf(OWNER), SUPERADMIN, RoleChange.GRANT)
        }.isInstanceOf(AdminPermissionDeniedException::class.java)
    }
}
