package com.plasurf.adminapi.taxonomy.adapter.inbound.web

import com.plasurf.adminapi.shared.auth.AuthenticatedAdmin
import com.plasurf.adminapi.shared.page.CursorScope
import com.plasurf.adminapi.shared.page.InvalidCursorException
import com.plasurf.adminapi.shared.page.PageLimit
import com.plasurf.adminapi.shared.page.web.PageResponse
import com.plasurf.adminapi.shared.page.web.SortKeyCursorCodec
import com.plasurf.adminapi.taxonomy.application.port.inbound.CreatePlaceLabelCommand
import com.plasurf.adminapi.taxonomy.application.port.inbound.CreatePlaceLabelUseCase
import com.plasurf.adminapi.taxonomy.application.port.inbound.ListPlaceLabelsQuery
import com.plasurf.adminapi.taxonomy.application.port.inbound.ListPlaceLabelsUseCase
import com.plasurf.adminapi.taxonomy.application.port.inbound.PlaceLabelPosition
import com.plasurf.adminapi.taxonomy.application.port.inbound.UpdatePlaceLabelCommand
import com.plasurf.adminapi.taxonomy.application.port.inbound.UpdatePlaceLabelUseCase
import com.plasurf.adminapi.taxonomy.domain.TaxonomyCode
import org.springframework.http.CacheControl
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
    private val cursors: SortKeyCursorCodec,
) {
    @GetMapping("/place-labels")
    suspend fun list(
        @AuthenticationPrincipal admin: AuthenticatedAdmin,
        @RequestParam(required = false) cursor: String?,
        @RequestParam(required = false) limit: String?,
    ): ResponseEntity<PageResponse<PlaceLabelResponse>> {
        val pageLimit = PageLimit.parse(limit)
        val scope = CursorScope(ROUTE, emptyMap(), admin.adminId.toString())
        val after = cursors.decode(cursor, scope, KEY_FIELDS)?.let(::positionOf)
        val page = listLabels.list(ListPlaceLabelsQuery(admin, after, pageLimit))
        return respond(
            HttpStatus.OK,
            PageResponse(page.items.map(PlaceLabelResponse::from), page.next?.let { cursors.encode(scope, mapOf(CODE to it.code)) }),
        )
    }

    @PostMapping("/place-labels")
    suspend fun create(
        @AuthenticationPrincipal admin: AuthenticatedAdmin,
        @RequestBody request: CreatePlaceLabelRequest,
    ): ResponseEntity<PlaceLabelResponse> {
        val errors = TaxonomyInput.Errors()
        val code = TaxonomyInput.bodyCode(request.code, errors)
        val name = TaxonomyInput.name(request.name, required = true, errors)
        val active = TaxonomyInput.active(request.active, errors)
        errors.throwIfAny()
        // CONTRACT-GAP(#51): active 생략 시 값이 계약에 없어 true(바로 부여할 수 있음)로 둔다.
        val command = CreatePlaceLabelCommand(actor = admin, code = code!!, name = name!!, active = active ?: true)
        return respond(HttpStatus.CREATED, PlaceLabelResponse.from(createLabel.create(command)))
    }

    @PatchMapping("/place-labels/{labelCode}")
    suspend fun update(
        @AuthenticationPrincipal admin: AuthenticatedAdmin,
        @PathVariable labelCode: String,
        @RequestBody request: UpdatePlaceLabelRequest,
    ): ResponseEntity<PlaceLabelResponse> {
        val code = TaxonomyInput.pathCode(labelCode, "labelCode")
        val errors = TaxonomyInput.Errors()
        val name = TaxonomyInput.name(request.name, required = false, errors)
        val active = TaxonomyInput.active(request.active, errors)
        errors.throwIfAny()
        return respond(HttpStatus.OK, PlaceLabelResponse.from(updateLabel.update(UpdatePlaceLabelCommand(admin, code, name, active))))
    }

    // 서버가 만든 값이 아니면 잘못된 커서다.
    private fun positionOf(key: Map<String, String>): PlaceLabelPosition =
        PlaceLabelPosition(TaxonomyCode.parse(key.getValue(CODE))?.value ?: throw InvalidCursorException())

    private fun <T : Any> respond(
        status: HttpStatus,
        body: T,
    ): ResponseEntity<T> = ResponseEntity.status(status).cacheControl(CacheControl.noStore().cachePrivate()).body(body)

    private companion object {
        const val ROUTE = "place-labels"
        const val CODE = "code"
        val KEY_FIELDS = setOf(CODE)
    }
}
