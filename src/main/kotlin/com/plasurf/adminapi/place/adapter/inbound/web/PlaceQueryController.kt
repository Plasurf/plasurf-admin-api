package com.plasurf.adminapi.place.adapter.inbound.web

import com.plasurf.adminapi.place.application.port.inbound.GetPlaceQuery
import com.plasurf.adminapi.place.application.port.inbound.GetPlaceUseCase
import com.plasurf.adminapi.place.application.port.inbound.PlaceFilter
import com.plasurf.adminapi.place.application.port.inbound.SearchPlacesQuery
import com.plasurf.adminapi.place.application.port.inbound.SearchPlacesUseCase
import com.plasurf.adminapi.shared.auth.AuthenticatedAdmin
import com.plasurf.adminapi.shared.error.ValidationFailedException
import com.plasurf.adminapi.shared.input.InputNormalization
import com.plasurf.adminapi.shared.page.CursorScope
import com.plasurf.adminapi.shared.page.PageLimit
import com.plasurf.adminapi.shared.page.web.CursorCodec
import com.plasurf.adminapi.shared.page.web.PageResponse
import com.plasurf.adminapi.shared.web.PRIVATE_NO_STORE
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * 관리할 장소 검색과 상세 조회. 근거: plasurf-docs design/api/admin.md "관리할 장소 검색", "관리용 장소 상세 조회",
 * openapi/admin/places.yaml
 *
 * 커서 범위는 경로, 정규화한 `q`·`businessStatus`·`primaryCategoryCode`, 현재 관리자다. 권한 검사는 유스케이스가 한다.
 */
@RestController
class PlaceQueryController(
    private val searchPlaces: SearchPlacesUseCase,
    private val getPlace: GetPlaceUseCase,
    private val cursors: CursorCodec,
) {
    @GetMapping("/places")
    suspend fun search(
        @AuthenticationPrincipal admin: AuthenticatedAdmin,
        @RequestParam(required = false) q: String?,
        @RequestParam(required = false) businessStatus: String?,
        @RequestParam(required = false) primaryCategoryCode: String?,
        @RequestParam(required = false) cursor: String?,
        @RequestParam(required = false) limit: String?,
    ): ResponseEntity<PageResponse<AdminPlaceSummaryResponse>> {
        val filter =
            PlaceFilter(
                text = searchTextOf(q),
                businessStatus = businessStatus?.let { PlaceApiValues.businessStatusOf(it) ?: throw ValidationFailedException() },
                primaryCategoryCode = primaryCategoryCode?.also { if (!CATEGORY_CODE.matches(it)) throw ValidationFailedException() },
            )
        val pageLimit = PageLimit.parse(limit)
        val conditions =
            listOf("q" to filter.text, "businessStatus" to businessStatus, "primaryCategoryCode" to filter.primaryCategoryCode)
                .mapNotNull { (name, value) -> value?.let { name to it } }
                .toMap()
        val scope = CursorScope(PLACES_ROUTE, conditions, admin.adminId.toString())
        val page = searchPlaces.search(SearchPlacesQuery(admin, filter, cursors.decode(cursor, scope, PlaceCursorKey), pageLimit))
        return ok(
            PageResponse(page.items.map(AdminPlaceSummaryResponse::from), page.next?.let { cursors.encode(scope, PlaceCursorKey, it) }),
        )
    }

    @GetMapping("/places/{placeId}")
    suspend fun get(
        @AuthenticationPrincipal admin: AuthenticatedAdmin,
        @PathVariable placeId: UUID,
    ): ResponseEntity<AdminPlaceResponse> = ok(AdminPlaceResponse.from(getPlace.get(GetPlaceQuery(admin, placeId))))

    /** 앞뒤 공백을 지우고 NFC로 정규화한 검색어. 비면 생략한 것과 같다. 널 문자는 DB로 넘길 수 없어 형식 오류로 막는다. */
    private fun searchTextOf(q: String?): String? {
        if (q != null && InputNormalization.hasUnstorableCharacter(q)) throw ValidationFailedException()
        return InputNormalization.optionalText(q)
    }

    private fun <T : Any> ok(body: T): ResponseEntity<T> = ResponseEntity.ok().cacheControl(PRIVATE_NO_STORE).body(body)

    private companion object {
        const val PLACES_ROUTE = "places"

        // plasurf-docs design/api/admin.md "분류 코드 형식과 오류"
        val CATEGORY_CODE = Regex("^[a-z][a-z0-9_]{1,31}$")
    }
}
