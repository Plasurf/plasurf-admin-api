package com.plasurf.adminapi.place.application.port.outbound

import com.plasurf.adminapi.place.domain.ConfirmedRegion
import com.plasurf.adminapi.place.domain.GeoPosition
import com.plasurf.adminapi.place.domain.PlaceContent
import com.plasurf.adminapi.place.domain.PlacePhoto
import java.time.Instant
import java.util.UUID

/** 장소 쓰기. 유스케이스가 연 트랜잭션 안에서 부른다. */
interface SavePlacesPort {
    /** 장소 행을 잠그고 현재 값을 읽는다. 분류와 사진 연결은 장소 행을 잠근 뒤에만 바뀌므로 함께 고정된다. */
    suspend fun lock(placeId: UUID): LockedPlace?

    /**
     * [codes] 중 활성인 카테고리의 코드. 행을 공유 잠금으로 잡아, 확인한 뒤 커밋하기 전에 비활성화되지 않게 한다
     * (plasurf-docs design/data-model.md `place_category_assignments`).
     */
    suspend fun lockActiveCategories(codes: Set<String>): Set<String>

    /** [codes] 중 활성인 레이블의 코드. [lockActiveCategories]와 같은 방식으로 잠근다. */
    suspend fun lockActiveLabels(codes: Set<String>): Set<String>

    /**
     * 편집 버전 1, 행정구역이 빈 장소를 넣는다. [at]을 관리자가 위치를 정한 시각으로도 남긴다. SGIS 배치가 이 시각이 있는 장소를
     * 먼저 조회한다 (plasurf-docs design/data-model.md `places`).
     */
    suspend fun insert(
        placeId: UUID,
        content: PlaceContent,
        at: Instant,
    )

    /**
     * [current]와 달라진 값을 저장하고 편집 버전을 1 올린다. 사진만 바뀌어 달라진 값이 없어도 버전은 올린다.
     * 좌표가 달라졌을 때만 행정구역을 비우고, 관리자가 위치를 정한 시각을 [at]으로 바꾼다.
     */
    suspend fun update(
        placeId: UUID,
        current: PlaceContent,
        updated: PlaceContent,
        at: Instant,
    )

    /**
     * 좌표가 아직 [position]인 장소에 [region]을 저장한다. 관리자의 편집이 아니라 편집 버전, 수정 시각, 위치를 정한 시각은
     * 바꾸지 않는다.
     *
     * @return 그사이 좌표가 바뀌어 저장하지 않았으면 `false`
     */
    suspend fun saveRegion(
        placeId: UUID,
        position: GeoPosition,
        region: ConfirmedRegion,
    ): Boolean
}

/** @property photos 연결된 사진. 표시 순서대로다 */
data class LockedPlace(
    val content: PlaceContent,
    val version: Long,
    val photos: List<PlacePhoto>,
)
