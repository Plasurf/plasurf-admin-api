package com.plasurf.adminapi.place.domain

import java.time.Instant
import java.util.UUID

/**
 * 장소에 연결하기 전의 공용 사진 업로드. 근거: plasurf-docs design/data-model.md `place_photo_uploads`
 *
 * @property displayStorageKey 표시용 파일의 객체 키. 장소에 연결하거나 삭제 작업을 등록하면 비운다
 * @property errorCode 처리 실패 코드. `FAILED`일 때만 있다
 * @property unattachedExpiresAt 변환을 마친 사진을 연결할 수 있는 기한
 */
data class PlacePhotoUpload(
    val id: UUID,
    val createdBy: UUID,
    val status: PlacePhotoUploadStatus,
    val displayStorageKey: String?,
    val errorCode: String?,
    val unattachedExpiresAt: Instant?,
) {
    /** 미첨부 기한이 지난 사진은 정리를 기다리는 동안에도 `DELETING`이다 (design/api/admin.md "공용 장소 사진 처리 상태 조회"). */
    fun statusAt(now: Instant): PlacePhotoUploadStatus {
        val expired = unattachedExpiresAt != null && !now.isBefore(unattachedExpiresAt)
        return if (status == PlacePhotoUploadStatus.READY && expired) PlacePhotoUploadStatus.DELETING else status
    }

    companion object {
        // 객체 키는 업로드 ID로만 정한다. 장소에 연결하거나 순서를 바꿔도 그대로 쓴다.
        // 근거: plasurf-docs design/data-model.md `place_photo_uploads`
        fun sourceKeyOf(uploadId: UUID): String = "places/$uploadId"

        fun displayKeyOf(uploadId: UUID): String = "places/$uploadId.webp"
    }
}

/** DB의 `status`와 이름이 같다. */
enum class PlacePhotoUploadStatus { PENDING, READY, FAILED, ATTACHED, DELETING }
