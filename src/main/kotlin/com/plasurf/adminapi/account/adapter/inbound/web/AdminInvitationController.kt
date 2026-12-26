package com.plasurf.adminapi.account.adapter.inbound.web

import com.plasurf.adminapi.account.adapter.inbound.AdminEmailInput
import com.plasurf.adminapi.account.application.port.inbound.InviteAdminCommand
import com.plasurf.adminapi.account.application.port.inbound.InviteAdminUseCase
import com.plasurf.adminapi.account.application.port.inbound.ReissueAdminInvitationCommand
import com.plasurf.adminapi.account.application.port.inbound.ReissueAdminInvitationUseCase
import com.plasurf.adminapi.account.domain.AdminInvalidException
import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.shared.auth.AuthenticatedAdmin
import com.plasurf.adminapi.shared.input.web.RequestBodyErrors
import com.plasurf.adminapi.shared.web.PRIVATE_NO_STORE
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.JsonNode
import java.util.UUID

/**
 * 관리자 초대와 초대 링크 재발급. 근거: plasurf-docs design/api/admin.md "관리자 초대", "관리자 초대 링크 재발급",
 * openapi/admin/accounts.yaml `AdminInviteRequest`, `AdminInvitationAccepted`
 *
 * `Origin` 검사는 보안 체인의 `OriginVerificationFilter`가 한다. 권한과 대상 범위 판정은 유스케이스가 한다.
 */
@RestController
class AdminInvitationController(
    private val invite: InviteAdminUseCase,
    private val reissue: ReissueAdminInvitationUseCase,
    private val emails: AdminEmailInput,
) {
    @PostMapping("/admin-invitations")
    suspend fun invite(
        @AuthenticationPrincipal admin: AuthenticatedAdmin,
        @RequestBody request: AdminInviteRequest,
    ): ResponseEntity<AdminAccountSummaryResponse> {
        val errors = RequestBodyErrors(::AdminInvalidException)
        val email = errors.string(request.email)?.let(emails::normalize)
        val roles = rolesOf(request.roleCodes, errors)
        errors.throwIfAny()
        val command = InviteAdminCommand(admin, email!!, roles!!)
        return respond(HttpStatus.CREATED, AdminAccountSummaryResponse.from(invite.invite(command)))
    }

    @PostMapping("/admins/{adminId}/invitations")
    suspend fun reissue(
        @AuthenticationPrincipal admin: AuthenticatedAdmin,
        @PathVariable adminId: UUID,
    ): ResponseEntity<AdminInvitationAcceptedResponse> {
        val delivery = reissue.reissue(ReissueAdminInvitationCommand(admin, adminId))
        return respond(HttpStatus.ACCEPTED, AdminInvitationAcceptedResponse(AdminInvitationDeliveryView.from(delivery)))
    }

    // OpenAPI: roleCodes는 SUPERADMIN만, 1개 이상, 중복 없음. 원소가 문자열이 아니면 형식 오류(400 VALIDATION_FAILED)이고,
    // 비었으면 REQUIRED, 부여할 수 없는 역할(OWNER, 알 수 없는 값)은 UNSUPPORTED_VALUE, 중복은 DUPLICATE로 400 ADMIN_INVALID다.
    // 둘 다 해당하면 함께 알린다.
    private fun rolesOf(
        node: JsonNode?,
        errors: RequestBodyErrors,
    ): Set<AdminRole>? {
        if (node == null || !node.isArray) return errors.malformed()
        val codes = (0 until node.size()).map { errors.string(node[it]) ?: return null }
        if (codes.isEmpty()) return errors.invalid(ROLE_CODES, "REQUIRED")
        val unsupported = codes.any { it !in GRANTABLE }
        if (unsupported) errors.invalid<Unit>(ROLE_CODES, "UNSUPPORTED_VALUE")
        if (codes.toSet().size != codes.size) errors.invalid<Unit>(ROLE_CODES, "DUPLICATE")
        return if (unsupported) null else codes.map(AdminRole::valueOf).toSet()
    }

    private fun <T : Any> respond(
        status: HttpStatus,
        body: T,
    ): ResponseEntity<T> = ResponseEntity.status(status).cacheControl(PRIVATE_NO_STORE).body(body)

    private companion object {
        const val ROLE_CODES = "roleCodes"

        /** 일반 기능에서 부여할 수 있는 역할. OWNER는 부여하지 않는다(policies/product-policy.md "관리자 계정과 역할"). */
        val GRANTABLE = setOf(AdminRole.SUPERADMIN.name)
    }
}

/**
 * OpenAPI: AdminInviteRequest. 필드를 JsonNode로 받아 타입 오류와 역할 오류를 계약대로 나눈다(타입이 있는 필드로 받으면 원소
 * 타입 오류와 OWNER가 모두 프레임워크 단계의 400이 된다).
 */
data class AdminInviteRequest(
    val email: JsonNode?,
    val roleCodes: JsonNode?,
) {
    override fun toString(): String = "AdminInviteRequest(roleCodes=$roleCodes)"
}

/** OpenAPI: AdminInvitationAccepted */
data class AdminInvitationAcceptedResponse(
    val invitationDelivery: AdminInvitationDeliveryView,
)
