package com.plasurf.adminapi.place.application.port.outbound

import com.plasurf.adminapi.place.domain.PlacePhoto
import com.plasurf.adminapi.place.domain.PlacePhotoUpload
import java.time.Instant
import java.util.UUID

/** 장소의 사진 연결 쓰기. 장소 행을 잠그거나 새로 넣은 트랜잭션 안에서 부른다. */
interface SavePlacePhotosPort {
    /** 업로드 행을 잠그고 읽는다. 없는 ID는 결과에 없다. 잠근 동안 다른 장소가 소비하거나 정리 작업이 지우지 못한다. */
    suspend fun lockUploads(uploadIds: Collection<UUID>): List<PlacePhotoUpload>

    /** 업로드를 소비한다. 표시용 객체 키는 장소 사진으로 옮겨 갔으므로 비운다. */
    suspend fun markAttached(uploadIds: Collection<UUID>)

    /** 장소의 사진을 [current]에서 [updated]의 순서와 내용으로 바꾸고, 빠진 사진의 파일은 삭제 작업에 등록한다. */
    suspend fun replace(
        placeId: UUID,
        current: List<PlacePhoto>,
        updated: List<PlacePhoto>,
        at: Instant,
    )
}
