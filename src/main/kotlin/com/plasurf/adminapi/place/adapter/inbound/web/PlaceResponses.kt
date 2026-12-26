package com.plasurf.adminapi.place.adapter.inbound.web

import com.plasurf.adminapi.place.application.port.inbound.PlaceDetailResult
import com.plasurf.adminapi.place.application.port.inbound.PlaceSummaryResult
import com.plasurf.adminapi.place.domain.BusinessStatus
import com.plasurf.adminapi.place.domain.GeoPosition
import com.plasurf.adminapi.place.domain.PlaceCategoryRef
import com.plasurf.adminapi.place.domain.PlaceRegion
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** 계약의 `businessStatus` 값과 저장 값의 변환. */
internal object PlaceApiValues {
    private val businessStatuses =
        mapOf(
            BusinessStatus.OPERATING to "operating",
            BusinessStatus.TEMPORARILY_CLOSED to "temporarilyClosed",
            BusinessStatus.CLOSED to "closed",
        )

    fun of(status: BusinessStatus): String = businessStatuses.getValue(status)

    fun businessStatusOf(value: String): BusinessStatus? = businessStatuses.entries.firstOrNull { it.value == value }?.key
}

/** OpenAPI: AdminPlaceSummary */
data class AdminPlaceSummaryResponse(
    val id: UUID,
    val name: String,
    val roadAddress: String?,
    val lotAddress: String?,
    val region: PlaceRegionView?,
    val position: GeoPositionView,
    val primaryCategory: PlaceCategoryRefView,
    val businessStatus: String,
    val photo: PlacePhotoUrlView?,
    val businessStatusVerifiedAt: Instant?,
) {
    companion object {
        fun from(result: PlaceSummaryResult) =
            with(result.place) {
                AdminPlaceSummaryResponse(
                    id = id,
                    name = name,
                    roadAddress = roadAddress,
                    lotAddress = lotAddress,
                    region = region?.let(PlaceRegionView::from),
                    position = GeoPositionView.from(position),
                    primaryCategory = PlaceCategoryRefView.from(primaryCategory),
                    businessStatus = PlaceApiValues.of(businessStatus),
                    photo = result.photoUrl?.let(::PlacePhotoUrlView),
                    businessStatusVerifiedAt = businessStatusVerifiedAt,
                )
            }
    }
}

/** OpenAPI: AdminPlace */
data class AdminPlaceResponse(
    val place: AdminPlaceDetailView,
    val version: String,
    val updatedAt: Instant,
    val businessStatusSource: String?,
    val businessStatusVerifiedAt: Instant?,
    val openedOn: LocalDate?,
    val openingSource: String?,
) {
    companion object {
        fun from(result: PlaceDetailResult) =
            with(result.place) {
                AdminPlaceResponse(
                    place = AdminPlaceDetailView.from(result),
                    version = version.toString(),
                    updatedAt = updatedAt,
                    businessStatusSource = businessStatusSource,
                    businessStatusVerifiedAt = overview.businessStatusVerifiedAt,
                    openedOn = openedOn,
                    openingSource = openingSource,
                )
            }
    }
}

/** 공용 장소 상세의 공용 필드. 관리자 응답의 `photos`에는 ID와 출처가 더 있다. */
data class AdminPlaceDetailView(
    val id: UUID,
    val name: String,
    val roadAddress: String?,
    val lotAddress: String?,
    val region: PlaceRegionView?,
    val position: GeoPositionView,
    val primaryCategory: PlaceCategoryRefView,
    val businessStatus: String,
    val photo: PlacePhotoUrlView?,
    val description: String?,
    val locationDetail: String?,
    val categories: List<PlaceCategoryRefView>,
    val labels: List<PlaceLabelRefView>,
    val photos: List<AdminPlacePhotoView>,
) {
    companion object {
        fun from(result: PlaceDetailResult): AdminPlaceDetailView {
            val detail = result.place
            val photos = detail.photos.map { AdminPlacePhotoView(it.id, result.photoUrls.getValue(it.id), it.source) }
            return with(detail.overview) {
                AdminPlaceDetailView(
                    id = id,
                    name = name,
                    roadAddress = roadAddress,
                    lotAddress = lotAddress,
                    region = region?.let(PlaceRegionView::from),
                    position = GeoPositionView.from(position),
                    primaryCategory = PlaceCategoryRefView.from(primaryCategory),
                    businessStatus = PlaceApiValues.of(businessStatus),
                    photo = photos.firstOrNull()?.let { PlacePhotoUrlView(it.url) },
                    description = detail.description,
                    locationDetail = detail.locationDetail,
                    categories = detail.categories.map(PlaceCategoryRefView::from),
                    labels = detail.labels.map { PlaceLabelRefView(it.code, it.name) },
                    photos = photos,
                )
            }
        }
    }
}

data class PlaceRegionView(
    val sido: String?,
    val sigungu: String?,
    val eupmyeondong: String?,
) {
    companion object {
        fun from(region: PlaceRegion) = PlaceRegionView(region.sido, region.sigungu, region.eupmyeondong)
    }
}

data class GeoPositionView(
    val latitude: Double,
    val longitude: Double,
) {
    companion object {
        fun from(position: GeoPosition) = GeoPositionView(position.latitude, position.longitude)
    }
}

data class PlaceCategoryRefView(
    val code: String,
    val name: String,
    val iconCode: String,
) {
    companion object {
        fun from(category: PlaceCategoryRef) = PlaceCategoryRefView(category.code, category.name, category.iconCode)
    }
}

data class PlaceLabelRefView(
    val code: String,
    val name: String,
)

data class PlacePhotoUrlView(
    val url: String,
)

data class AdminPlacePhotoView(
    val id: UUID,
    val url: String,
    val source: String?,
)
