package com.plasurf.adminapi.place.application.port.inbound

import com.plasurf.adminapi.place.domain.PlaceChanges
import com.plasurf.adminapi.shared.auth.AuthenticatedAdmin
import java.util.UUID

/** `POST /places`. */
interface CreatePlaceUseCase {
    suspend fun create(command: CreatePlaceCommand): PlaceDetailResult
}

/** `PATCH /places/{placeId}`. 없으면 `404 NOT_FOUND`, 버전이 다르면 `409 PLACE_VERSION_CONFLICT`. */
interface UpdatePlaceUseCase {
    suspend fun update(command: UpdatePlaceCommand): PlaceDetailResult
}

/** @property content 이름·좌표·카테고리·대표 카테고리가 있다 */
data class CreatePlaceCommand(
    val actor: AuthenticatedAdmin,
    val content: PlaceChanges,
    val photos: List<PlacePhotoInput>,
)

/**
 * @property expectedVersion 편집을 시작할 때 받은 `version`. 숫자로 바꾸지 않고 문자열로 비교한다
 * @property photos 사진 전체의 새 순서. `null`이면 그대로 둔다
 */
data class UpdatePlaceCommand(
    val actor: AuthenticatedAdmin,
    val placeId: UUID,
    val expectedVersion: String,
    val changes: PlaceChanges,
    val photos: List<PlacePhotoInput>?,
)

sealed interface PlacePhotoInput {
    /** 이미 장소에 연결된 사진. */
    data class Existing(
        val photoId: UUID,
    ) : PlacePhotoInput

    /** 새로 올린 사진. [source]는 사진 출처이고 없으면 `null`이다. */
    data class Upload(
        val uploadId: UUID,
        val source: String?,
    ) : PlacePhotoInput
}
