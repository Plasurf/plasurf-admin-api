package com.plasurf.adminapi.account.adapter.inbound.web

import com.plasurf.adminapi.account.application.port.inbound.ChangeAdminRoleCommand
import com.plasurf.adminapi.account.application.port.inbound.GrantAdminRoleUseCase
import com.plasurf.adminapi.account.application.port.inbound.RevokeAdminRoleUseCase
import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.shared.auth.AuthenticatedAdmin
import com.plasurf.adminapi.shared.error.DomainException
import com.plasurf.adminapi.shared.error.ErrorKind
import org.springframework.http.CacheControl
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * 관리자 역할 부여·해제. 근거: plasurf-docs design/api/admin.md "관리자 역할 부여", "관리자 역할 해제", openapi/admin/accounts.yaml
 *
 * `Origin` 검사는 보안 체인의 `OriginVerificationFilter`가 한다. 권한과 대상 범위 판정은 유스케이스가 한다.
 */
@RestController
class AdminRoleController(
    private val grantRole: GrantAdminRoleUseCase,
    private val revokeRole: RevokeAdminRoleUseCase,
) {
    @PutMapping("/admins/{adminId}/roles/{roleCode}")
    suspend fun grant(
        @AuthenticationPrincipal admin: AuthenticatedAdmin,
        @PathVariable adminId: UUID,
        @PathVariable roleCode: String,
    ): ResponseEntity<Void> {
        grantRole.grant(ChangeAdminRoleCommand(admin, adminId, manageableRole(roleCode)))
        return noContent()
    }

    @DeleteMapping("/admins/{adminId}/roles/{roleCode}")
    suspend fun revoke(
        @AuthenticationPrincipal admin: AuthenticatedAdmin,
        @PathVariable adminId: UUID,
        @PathVariable roleCode: String,
    ): ResponseEntity<Void> {
        revokeRole.revoke(ChangeAdminRoleCommand(admin, adminId, manageableRole(roleCode)))
        return noContent()
    }

    // OpenAPI의 roleCode enum은 SUPERADMIN뿐이다. OWNER를 포함한 그 밖의 값은 경로 형식 오류 400 VALIDATION_FAILED다.
    private fun manageableRole(roleCode: String): AdminRole =
        AdminRole.SUPERADMIN.takeIf { it.name == roleCode }
            ?: throw DomainException(ErrorKind.INVALID, "VALIDATION_FAILED", "입력값을 확인해 주세요.")

    private fun noContent(): ResponseEntity<Void> = ResponseEntity.noContent().cacheControl(CacheControl.noStore().cachePrivate()).build()
}
