package com.plasurf.adminapi.taxonomy.adapter.inbound.web

import com.plasurf.adminapi.shared.auth.AuthenticatedAdmin
import com.plasurf.adminapi.shared.page.CursorScope
import com.plasurf.adminapi.shared.page.InvalidCursorException
import com.plasurf.adminapi.shared.page.PageLimit
import com.plasurf.adminapi.shared.page.web.CursorCodec
import com.plasurf.adminapi.shared.page.web.PageResponse
import com.plasurf.adminapi.shared.web.PRIVATE_NO_STORE
import com.plasurf.adminapi.taxonomy.application.port.inbound.CreatePlaceLabelCommand
import com.plasurf.adminapi.taxonomy.application.port.inbound.CreatePlaceLabelUseCase
import com.plasurf.adminapi.taxonomy.application.port.inbound.ListPlaceLabelsQuery
import com.plasurf.adminapi.taxonomy.application.port.inbound.ListPlaceLabelsUseCase
import com.plasurf.adminapi.taxonomy.application.port.inbound.PlaceLabelPosition
import com.plasurf.adminapi.taxonomy.application.port.inbound.UpdatePlaceLabelCommand
import com.plasurf.adminapi.taxonomy.application.port.inbound.UpdatePlaceLabelUseCase
import com.plasurf.adminapi.taxonomy.domain.TaxonomyCode
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * 레이블 목록·등록·수정. 근거: plasurf-docs design/api/admin.md "레이블 목록 조회", "레이블 등록", "레이블 수정",
 * openapi/admin/taxonomy.yaml
 *
 * 요청 형식은 여기서 검사하고, 권한·대상 존재 판정은 유스케이스가 한다. 커서 범위는 경로와 현재 관리자다(조회 조건 없음).
 */
@RestController
class PlaceLabelController(
    private val listLabels: ListPlaceLabelsUseCase,
    private val createLabel: CreatePlaceLabelUseCase,
    private val updateLabel: UpdatePlaceLabelUseCase,
    private val cursors: CursorCodec,
) {
    @GetMapping("/place-labels")
    suspend fun list(
        @AuthenticationPrincipal admin: AuthenticatedAdmin,
        @RequestParam(required = false) cursor: String?,
        @RequestParam(required = false) limit: String?,
    ): ResponseEntity<PageResponse<PlaceLabelResponse>> {
        val pageLimit = PageLimit.parse(limit)
        val scope = CursorScope(ROUTE, emptyMap(), admin.adminId.toString())
        val after = cursors.decode(cursor, scope, PlaceLabelCursorKey)
        val page = listLabels.list(ListPlaceLabelsQuery(admin, after, pageLimit))
        return respond(
            HttpStatus.OK,
            PageResponse(page.items.map(PlaceLabelResponse::from), page.next?.let { cursors.encode(scope, PlaceLabelCursorKey, it) }),
        )
    }

    @PostMapping("/place-labels")
    suspend fun create(
        @AuthenticationPrincipal admin: AuthenticatedAdmin,
        @RequestBody request: CreatePlaceLabelRequest,
    ): ResponseEntity<PlaceLabelResponse> {
        val errors = TaxonomyInput.errors()
        val code = TaxonomyInput.bodyCode(request.code, errors)
        val name = TaxonomyInput.name(request.name, required = true, errors)
        val description = TaxonomyInput.description(request.description, errors)
        val type = TaxonomyInput.labelType(request.type, required = true, errors)
        val active = TaxonomyInput.active(request.active, errors)
        errors.throwIfAny()
        val command =
            CreatePlaceLabelCommand(
                actor = admin,
                code = code!!,
                name = name!!,
                description = description?.value,
                type = type!!,
                // 생략하면 활성으로 등록한다(design/api/admin.md "분류 이름과 활성 여부").
                active = active ?: true,
            )
        return respond(HttpStatus.CREATED, PlaceLabelResponse.from(createLabel.create(command)))
    }

    @PatchMapping("/place-labels/{labelCode}")
    suspend fun update(
        @AuthenticationPrincipal admin: AuthenticatedAdmin,
        @PathVariable labelCode: String,
        @RequestBody request: UpdatePlaceLabelRequest,
    ): ResponseEntity<PlaceLabelResponse> {
        val code = TaxonomyInput.pathCode(labelCode)
        val errors = TaxonomyInput.errors()
        val name = TaxonomyInput.name(request.name, required = false, errors)
        val description = TaxonomyInput.description(request.description, errors)
        val type = TaxonomyInput.labelType(request.type, required = false, errors)
        val active = TaxonomyInput.active(request.active, errors)
        errors.throwIfAny()
        val result = updateLabel.update(UpdatePlaceLabelCommand(admin, code, name, description, type, active))
        return respond(HttpStatus.OK, PlaceLabelResponse.from(result))
    }

    private fun <T : Any> respond(
        status: HttpStatus,
        body: T,
    ): ResponseEntity<T> = ResponseEntity.status(status).cacheControl(PRIVATE_NO_STORE).body(body)

    private companion object {
        const val ROUTE = "place-labels"
    }
}
