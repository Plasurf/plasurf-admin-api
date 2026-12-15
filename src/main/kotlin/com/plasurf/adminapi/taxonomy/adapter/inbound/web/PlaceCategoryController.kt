package com.plasurf.adminapi.taxonomy.adapter.inbound.web

import com.plasurf.adminapi.shared.auth.AuthenticatedAdmin
import com.plasurf.adminapi.shared.page.CursorScope
import com.plasurf.adminapi.shared.page.InvalidCursorException
import com.plasurf.adminapi.shared.page.PageLimit
import com.plasurf.adminapi.shared.page.web.PageResponse
import com.plasurf.adminapi.shared.page.web.SortKeyCursorCodec
import com.plasurf.adminapi.taxonomy.application.port.inbound.CreatePlaceCategoryCommand
import com.plasurf.adminapi.taxonomy.application.port.inbound.CreatePlaceCategoryUseCase
import com.plasurf.adminapi.taxonomy.application.port.inbound.ListPlaceCategoriesQuery
import com.plasurf.adminapi.taxonomy.application.port.inbound.ListPlaceCategoriesUseCase
import com.plasurf.adminapi.taxonomy.application.port.inbound.PlaceCategoryPosition
import com.plasurf.adminapi.taxonomy.application.port.inbound.UpdatePlaceCategoryCommand
import com.plasurf.adminapi.taxonomy.application.port.inbound.UpdatePlaceCategoryUseCase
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
 * 카테고리 목록·등록·수정. 근거: plasurf-docs design/api/admin.md "카테고리 목록 조회", "카테고리 등록", "카테고리 수정",
 * openapi/admin/taxonomy.yaml
 *
 * 요청 형식(경로 코드, 본문 필드)은 여기서 검사하고, 권한·대상 존재·대표 연결 판정은 유스케이스가 한다. `Origin` 검사는 보안 체인의
 * `OriginVerificationFilter`가 한다. 커서 범위는 경로와 현재 관리자다(조회 조건 없음).
 */
@RestController
class PlaceCategoryController(
    private val listCategories: ListPlaceCategoriesUseCase,
    private val createCategory: CreatePlaceCategoryUseCase,
    private val updateCategory: UpdatePlaceCategoryUseCase,
    private val cursors: SortKeyCursorCodec,
) {
    @GetMapping("/place-categories")
    suspend fun list(
        @AuthenticationPrincipal admin: AuthenticatedAdmin,
        @RequestParam(required = false) cursor: String?,
        @RequestParam(required = false) limit: String?,
    ): ResponseEntity<PageResponse<PlaceCategoryResponse>> {
        val pageLimit = PageLimit.parse(limit)
        val scope = CursorScope(ROUTE, emptyMap(), admin.adminId.toString())
        val after = cursors.decode(cursor, scope, KEY_FIELDS)?.let(::positionOf)
        val page = listCategories.list(ListPlaceCategoriesQuery(admin, after, pageLimit))
        return respond(
            HttpStatus.OK,
            PageResponse(page.items.map(PlaceCategoryResponse::from), page.next?.let { cursors.encode(scope, keyOf(it)) }),
        )
    }

    @PostMapping("/place-categories")
    suspend fun create(
        @AuthenticationPrincipal admin: AuthenticatedAdmin,
        @RequestBody request: CreatePlaceCategoryRequest,
    ): ResponseEntity<PlaceCategoryResponse> {
        val errors = TaxonomyInput.Errors()
        val code = TaxonomyInput.bodyCode(request.code, errors)
        val name = TaxonomyInput.name(request.name, required = true, errors)
        val sortOrder = TaxonomyInput.sortOrder(request.sortOrder, errors)
        val active = TaxonomyInput.active(request.active, errors)
        val icon = TaxonomyInput.icon(request.iconCode, required = true, errors)
        errors.throwIfAny()
        val command =
            CreatePlaceCategoryCommand(
                actor = admin,
                code = code!!,
                name = name!!,
                icon = icon!!,
                // 기본값 0은 OpenAPI AdminCategoryCreate.sortOrder default다.
                sortOrder = sortOrder ?: 0,
                // CONTRACT-GAP(#51): active 생략 시 값이 계약에 없어 true(바로 부여할 수 있음)로 둔다.
                active = active ?: true,
            )
        return respond(HttpStatus.CREATED, PlaceCategoryResponse.from(createCategory.create(command)))
    }

    @PatchMapping("/place-categories/{categoryCode}")
    suspend fun update(
        @AuthenticationPrincipal admin: AuthenticatedAdmin,
        @PathVariable categoryCode: String,
        @RequestBody request: UpdatePlaceCategoryRequest,
    ): ResponseEntity<PlaceCategoryResponse> {
        val code = TaxonomyInput.pathCode(categoryCode, "categoryCode")
        val errors = TaxonomyInput.Errors()
        val name = TaxonomyInput.name(request.name, required = false, errors)
        val sortOrder = TaxonomyInput.sortOrder(request.sortOrder, errors)
        val active = TaxonomyInput.active(request.active, errors)
        val icon = TaxonomyInput.icon(request.iconCode, required = false, errors)
        errors.throwIfAny()
        val result = updateCategory.update(UpdatePlaceCategoryCommand(admin, code, name, icon, sortOrder, active))
        return respond(HttpStatus.OK, PlaceCategoryResponse.from(result))
    }

    private fun keyOf(position: PlaceCategoryPosition) = mapOf(SORT_ORDER to position.sortOrder.toString(), CODE to position.code)

    // 서버가 만든 값이 아니면 잘못된 커서다. 정수는 다시 문자열로 만들어 같은지 보고("+1", "01" 거절), 코드는 형식을 본다.
    private fun positionOf(key: Map<String, String>): PlaceCategoryPosition {
        val rawSortOrder = key.getValue(SORT_ORDER)
        val sortOrder = rawSortOrder.toIntOrNull()?.takeIf { it.toString() == rawSortOrder } ?: throw InvalidCursorException()
        val code = TaxonomyCode.parse(key.getValue(CODE)) ?: throw InvalidCursorException()
        return PlaceCategoryPosition(sortOrder, code.value)
    }

    private fun <T : Any> respond(
        status: HttpStatus,
        body: T,
    ): ResponseEntity<T> = ResponseEntity.status(status).cacheControl(CacheControl.noStore().cachePrivate()).body(body)

    private companion object {
        const val ROUTE = "place-categories"
        const val SORT_ORDER = "sortOrder"
        const val CODE = "code"
        val KEY_FIELDS = setOf(SORT_ORDER, CODE)
    }
}
