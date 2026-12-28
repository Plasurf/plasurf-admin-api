package com.plasurf.adminapi.place.domain

import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** 저장된 영업 상태. 이름이 곧 `places.business_status` 값이다. 근거: plasurf-docs design/data-model.md `places` */
enum class BusinessStatus {
    OPERATING,
    TEMPORARILY_CLOSED,
    CLOSED,
}

/** 저장된 행정구역 이름. 확인되지 않은 단계는 `null`이다. */
data class PlaceRegion(
    val sido: String?,
    val sigungu: String?,
    val eupmyeondong: String?,
) {
    companion object {
        /** 이름이 하나도 없으면 `null`(plasurf-docs design/api/places-and-records.md "장소 응답 형식"). */
        fun of(
            sido: String?,
            sigungu: String?,
            eupmyeondong: String?,
        ): PlaceRegion? = if (sido == null && sigungu == null && eupmyeondong == null) null else PlaceRegion(sido, sigungu, eupmyeondong)
    }
}

/**
 * 좌표로 확인한 행정구역. 근거: plasurf-docs design/data-model.md `places`
 *
 * @property names 이름이 하나도 없으면 `null`. 코드만 확인됐을 수 있다
 * @property sigunguCode SGIS의 시·도 코드와 시·군·구 코드를 이은 값. 회원 API의 HOT 지역 집계에 쓴다
 */
data class ConfirmedRegion(
    val names: PlaceRegion?,
    val sigunguCode: String?,
) {
    companion object {
        /** 확인한 이름도 코드도 없으면 `null`. */
        fun of(
            sido: String?,
            sigungu: String?,
            sigunguCode: String?,
            eupmyeondong: String?,
        ): ConfirmedRegion? {
            val names = PlaceRegion.of(sido, sigungu, eupmyeondong)
            return if (names == null && sigunguCode == null) null else ConfirmedRegion(names, sigunguCode)
        }
    }
}

/** WGS84 좌표. */
data class GeoPosition(
    val latitude: Double,
    val longitude: Double,
)

data class PlaceCategoryRef(
    val code: String,
    val name: String,
    val iconCode: String,
)

data class PlaceLabelRef(
    val code: String,
    val name: String,
)

/** 장소에 연결된 공용 사진. [storageKey]는 표시용 객체 키이고 응답에 그대로 내보내지 않는다. */
data class PlacePhoto(
    val id: UUID,
    val storageKey: String,
    val source: String?,
)

/** 목록과 상세에 함께 쓰는 장소 기본 정보. 근거: plasurf-docs design/data-model.md `places` */
data class PlaceOverview(
    val id: UUID,
    val name: String,
    val roadAddress: String?,
    val lotAddress: String?,
    val region: PlaceRegion?,
    val position: GeoPosition,
    val primaryCategory: PlaceCategoryRef,
    val businessStatus: BusinessStatus,
    val businessStatusVerifiedAt: Instant?,
)

/**
 * 관리용 장소 상세.
 *
 * @property categories 대표를 포함한 카테고리. 정렬 순서, 같으면 코드 순이다. 비활성 분류도 연결돼 있으면 넣는다
 * @property labels 코드 순
 * @property photos 표시 순서대로. 첫 번째가 대표 사진이다
 * @property version 편집 버전. 양수다
 */
data class PlaceDetail(
    val overview: PlaceOverview,
    val description: String?,
    val locationDetail: String?,
    val categories: List<PlaceCategoryRef>,
    val labels: List<PlaceLabelRef>,
    val photos: List<PlacePhoto>,
    val version: Long,
    val updatedAt: Instant,
    val businessStatusSource: String?,
    val openedOn: LocalDate?,
    val openingSource: String?,
)
