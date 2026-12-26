package com.plasurf.adminapi.place.application.port.outbound

import com.plasurf.adminapi.place.application.port.inbound.PlaceFilter
import com.plasurf.adminapi.place.application.port.inbound.PlacePosition
import com.plasurf.adminapi.place.domain.PlaceDetail
import com.plasurf.adminapi.place.domain.PlaceOverview
import java.util.UUID

/** 장소 읽기. 유스케이스가 연 트랜잭션 안에서 부른다. */
interface LoadPlacesPort {
    /** 이름(코드 포인트 순), 같으면 ID 오름차순으로 [after] 다음부터 최대 [count]건. */
    suspend fun findPage(
        filter: PlaceFilter,
        after: PlacePosition?,
        count: Int,
    ): List<PlaceOverview>

    /** 장소별 대표 사진(순번 1)의 객체 키. 사진이 없는 장소는 결과에 없다. */
    suspend fun primaryPhotoKeysOf(placeIds: Collection<UUID>): Map<UUID, String>

    suspend fun detailOf(placeId: UUID): PlaceDetail?
}
