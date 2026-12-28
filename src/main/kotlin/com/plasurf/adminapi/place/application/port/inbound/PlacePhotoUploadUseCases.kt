package com.plasurf.adminapi.place.application.port.inbound

import com.plasurf.adminapi.place.domain.PlacePhotoUploadStatus
import com.plasurf.adminapi.shared.auth.AuthenticatedAdmin
import java.time.Instant
import java.util.UUID

/** `POST /place-photo-uploads`. */
interface IssuePlacePhotoUploadUseCase {
    suspend fun issue(command: IssuePlacePhotoUploadCommand): IssuedPlacePhotoUpload
}

/** `GET /place-photo-uploads/{uploadId}`. 없거나 다른 관리자가 시작한 업로드면 `404 NOT_FOUND`. */
interface GetPlacePhotoUploadUseCase {
    suspend fun get(query: GetPlacePhotoUploadQuery): PlacePhotoUploadResult
}

/** @property contentType 브라우저가 원본을 보낼 때 쓸 MIME 타입 */
data class IssuePlacePhotoUploadCommand(
    val actor: AuthenticatedAdmin,
    val contentType: String,
)

/**
 * @property url 원본을 `PUT`으로 올릴 서명 URL
 * @property headers 브라우저가 `PUT`에 그대로 보내야 하는 헤더
 * @property expiresAt [url]의 만료 시각
 */
data class IssuedPlacePhotoUpload(
    val uploadId: UUID,
    val url: String,
    val headers: Map<String, String>,
    val expiresAt: Instant,
)

data class GetPlacePhotoUploadQuery(
    val actor: AuthenticatedAdmin,
    val uploadId: UUID,
)

/** @property previewUrl 표시용 사진의 서명 URL. `READY`일 때만 있다 */
data class PlacePhotoUploadResult(
    val uploadId: UUID,
    val status: PlacePhotoUploadStatus,
    val errorCode: String?,
    val previewUrl: String?,
)
