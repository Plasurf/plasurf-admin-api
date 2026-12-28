package com.plasurf.adminapi.place.application.port.outbound

import com.plasurf.adminapi.place.domain.PlacePhotoUpload
import java.time.Instant
import java.util.UUID

/** 사진 업로드 저장. 호출하는 유스케이스가 연 트랜잭션 안에서 돈다. */
interface SavePlacePhotoUploadPort {
    suspend fun insert(upload: NewPlacePhotoUpload)
}

/** 사진 업로드 읽기. 호출하는 유스케이스가 연 트랜잭션 안에서 돈다. */
interface LoadPlacePhotoUploadPort {
    suspend fun find(uploadId: UUID): PlacePhotoUpload?
}

/** @property uploadExpiresAt 발급한 업로드 주소의 만료 시각 */
data class NewPlacePhotoUpload(
    val id: UUID,
    val createdBy: UUID,
    val sourceStorageKey: String,
    val displayStorageKey: String,
    val uploadExpiresAt: Instant,
    val createdAt: Instant,
)
