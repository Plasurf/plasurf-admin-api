package com.plasurf.adminapi.place.application.port.inbound

import com.plasurf.adminapi.place.domain.BusinessStatus
import com.plasurf.adminapi.place.domain.PlaceDetail
import com.plasurf.adminapi.place.domain.PlaceOverview
import com.plasurf.adminapi.shared.auth.AuthenticatedAdmin
import com.plasurf.adminapi.shared.page.PageLimit
import com.plasurf.adminapi.shared.page.PageSlice
import java.util.UUID

/** `GET /places`. 이름(코드 포인트 순)·ID 오름차순이고, 휴업·폐업 장소도 찾는다. */
interface SearchPlacesUseCase {
    suspend fun search(query: SearchPlacesQuery): PageSlice<PlaceSummaryResult, PlacePosition>
}

/** `GET /places/{placeId}`. 없으면 `404 NOT_FOUND`. */
interface GetPlaceUseCase {
    suspend fun get(query: GetPlaceQuery): PlaceDetailResult
}

/** 장소 목록의 정렬 위치. 이 위치 "다음"부터 읽는다. */
data class PlacePosition(
    val name: String,
    val id: UUID,
)

/** 목록 조건. 제공한 조건을 모두 적용하고 `null`은 적용하지 않는다. */
data class PlaceFilter(
    /** 앞뒤 공백을 지우고 NFC로 정규화한 검색어. 비어 있지 않다 */
    val text: String?,
    val businessStatus: BusinessStatus?,
    val primaryCategoryCode: String?,
)

data class SearchPlacesQuery(
    val actor: AuthenticatedAdmin,
    val filter: PlaceFilter,
    val after: PlacePosition?,
    val limit: PageLimit,
)

data class GetPlaceQuery(
    val actor: AuthenticatedAdmin,
    val placeId: UUID,
)

/** @property photoUrl 대표 사진의 서명 URL. 사진이 없으면 `null` */
data class PlaceSummaryResult(
    val place: PlaceOverview,
    val photoUrl: String?,
)

/** @property photoUrls 사진 ID별 서명 URL. [PlaceDetail.photos]의 모든 사진이 있다 */
data class PlaceDetailResult(
    val place: PlaceDetail,
    val photoUrls: Map<UUID, String>,
)
