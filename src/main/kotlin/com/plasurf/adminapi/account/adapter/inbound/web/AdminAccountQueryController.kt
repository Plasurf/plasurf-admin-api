package com.plasurf.adminapi.account.adapter.inbound.web

import com.plasurf.adminapi.account.application.port.inbound.GetAdminAccountQuery
import com.plasurf.adminapi.account.application.port.inbound.GetAdminAccountUseCase
import com.plasurf.adminapi.account.application.port.inbound.ListAdminAccountsQuery
import com.plasurf.adminapi.account.application.port.inbound.ListAdminAccountsUseCase
import com.plasurf.adminapi.account.application.port.inbound.ListAdminRoleAssignmentsQuery
import com.plasurf.adminapi.account.application.port.inbound.ListAdminRoleAssignmentsUseCase
import com.plasurf.adminapi.shared.auth.AuthenticatedAdmin
import com.plasurf.adminapi.shared.error.DomainException
import com.plasurf.adminapi.shared.error.ErrorKind
import com.plasurf.adminapi.shared.input.InputNormalization
import com.plasurf.adminapi.shared.page.CursorScope
import com.plasurf.adminapi.shared.page.PageLimit
import com.plasurf.adminapi.shared.page.TimeIdCursorKey
import com.plasurf.adminapi.shared.page.web.CursorCodec
import com.plasurf.adminapi.shared.page.web.PageResponse
import jakarta.validation.Validator
import org.springframework.http.CacheControl
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * 관리자 목록·상세·역할 이력 조회. 근거: plasurf-docs design/api/admin.md "관리자 초대와 역할", openapi/admin/accounts.yaml
 *
 * 커서는 API 개념이라 여기서 만들고 읽는다. 범위는 경로(경로 변수 포함), `limit`·`cursor`를 뺀 조회 조건, 현재 관리자다
 * (plasurf-docs design/api/README.md "페이지 조회"). 권한 검사는 유스케이스가 한다.
 */
@RestController
class AdminAccountQueryController(
    private val listAccounts: ListAdminAccountsUseCase,
    private val getAccount: GetAdminAccountUseCase,
    private val listRoleAssignments: ListAdminRoleAssignmentsUseCase,
    private val cursors: CursorCodec,
    private val validator: Validator,
) {
    @GetMapping("/admins")
    suspend fun list(
        @AuthenticationPrincipal admin: AuthenticatedAdmin,
        @RequestParam(required = false) email: String?,
        @RequestParam(required = false) cursor: String?,
        @RequestParam(required = false) limit: String?,
    ): ResponseEntity<PageResponse<AdminAccountSummaryResponse>> {
        val normalizedEmail = email?.let(::normalizeEmail)
        val pageLimit = PageLimit.parse(limit)
        val scope = CursorScope(ADMINS_ROUTE, listOfNotNull(normalizedEmail?.let { "email" to it }).toMap(), admin.adminId.toString())
        val page =
            listAccounts.list(
                ListAdminAccountsQuery(admin, normalizedEmail, cursors.decode(cursor, scope, TimeIdCursorKey), pageLimit),
            )
        return ok(
            PageResponse(page.items.map(AdminAccountSummaryResponse::from), page.next?.let { cursors.encode(scope, TimeIdCursorKey, it) }),
        )
    }

    @GetMapping("/admins/{adminId}")
    suspend fun get(
        @AuthenticationPrincipal admin: AuthenticatedAdmin,
        @PathVariable adminId: UUID,
    ): ResponseEntity<AdminAccountDetailResponse> =
        ok(AdminAccountDetailResponse.from(getAccount.get(GetAdminAccountQuery(admin, adminId))))

    @GetMapping("/admins/{adminId}/role-assignments")
    suspend fun roleAssignments(
        @AuthenticationPrincipal admin: AuthenticatedAdmin,
        @PathVariable adminId: UUID,
        @RequestParam(required = false) cursor: String?,
        @RequestParam(required = false) limit: String?,
    ): ResponseEntity<PageResponse<AdminRoleAssignmentResponse>> {
        val pageLimit = PageLimit.parse(limit)
        // 커서는 조회하는 관리자 ID에도 묶는다 (plasurf-docs design/api/admin.md "관리자 역할 이력 조회").
        val scope = CursorScope("$ROLE_ASSIGNMENTS_ROUTE:$adminId", emptyMap(), admin.adminId.toString())
        val page =
            listRoleAssignments.list(
                ListAdminRoleAssignmentsQuery(admin, adminId, cursors.decode(cursor, scope, TimeIdCursorKey), pageLimit),
            )
        return ok(
            PageResponse(page.items.map(AdminRoleAssignmentResponse::from), page.next?.let { cursors.encode(scope, TimeIdCursorKey, it) }),
        )
    }

    // 계약: "정규화한 이메일과 정확히 일치". 저장할 수 없는 문자는 바꾸지 않고 입력 오류이고(docs/conventions.md "입력 검증"),
    // 정리한 값이 이메일 형식이 아니면 400 VALIDATION_FAILED다(OpenAPI format: email).
    private fun normalizeEmail(raw: String): String {
        if (InputNormalization.hasUnstorableCharacter(raw)) throw invalid()
        val email = InputNormalization.email(raw)
        if (email.isEmpty() || validator.validateValue(AdminEmailFilter::class.java, "email", email).isNotEmpty()) throw invalid()
        return email
    }

    private fun <T : Any> ok(body: T): ResponseEntity<T> =
        ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate()).body(body)

    private fun invalid() = DomainException(ErrorKind.INVALID, "VALIDATION_FAILED", "입력값을 확인해 주세요.")

    private companion object {
        const val ADMINS_ROUTE = "admins"
        const val ROLE_ASSIGNMENTS_ROUTE = "admins/role-assignments"
    }
}
