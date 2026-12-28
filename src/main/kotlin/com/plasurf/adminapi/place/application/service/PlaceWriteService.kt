package com.plasurf.adminapi.place.application.service

import com.plasurf.adminapi.place.application.port.inbound.CreatePlaceCommand
import com.plasurf.adminapi.place.application.port.inbound.CreatePlaceUseCase
import com.plasurf.adminapi.place.application.port.inbound.PlaceDetailResult
import com.plasurf.adminapi.place.application.port.inbound.PlacePhotoInput
import com.plasurf.adminapi.place.application.port.inbound.UpdatePlaceCommand
import com.plasurf.adminapi.place.application.port.inbound.UpdatePlaceUseCase
import com.plasurf.adminapi.place.application.port.outbound.LoadPlacesPort
import com.plasurf.adminapi.place.application.port.outbound.SavePlacePhotosPort
import com.plasurf.adminapi.place.application.port.outbound.SavePlacesPort
import com.plasurf.adminapi.place.application.port.outbound.SignPlacePhotoUrlsPort
import com.plasurf.adminapi.place.domain.PlaceChangeRules
import com.plasurf.adminapi.place.domain.PlaceChanges
import com.plasurf.adminapi.place.domain.PlaceEditing
import com.plasurf.adminapi.place.domain.PlaceInvalidException
import com.plasurf.adminapi.place.domain.PlaceNotFoundException
import com.plasurf.adminapi.place.domain.PlacePhoto
import com.plasurf.adminapi.place.domain.PlacePhotoUploadStatus
import com.plasurf.adminapi.place.domain.PlacePhotoUploadUnavailableException
import com.plasurf.adminapi.place.domain.PlaceVersionConflictException
import com.plasurf.adminapi.shared.auth.AdminPermission
import com.plasurf.adminapi.shared.error.FieldError
import com.plasurf.adminapi.shared.persistence.TransactionPort
import com.plasurf.adminapi.shared.time.nowInMicros
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.util.UUID

/**
 * 공용 장소 등록과 수정. 근거: plasurf-docs design/api/admin.md "공용 장소 등록", "공용 장소 수정", design/data-model.md `places`
 *
 * - 둘 다 SUPERADMIN(`OPERATE`)이 필요하고, 권한을 대상 존재 확인보다 먼저 본다.
 * - 요청 본문만으로 알 수 있는 값 오류는 장소를 찾기 전에 알린다.
 * - 수정은 장소 행을 잠근 뒤 버전을 비교한다. 실제로 바뀐 값이 있을 때만 저장하고 버전을 올린다.
 * - 잠금 순서는 장소 → 카테고리 → 레이블 → 사진 업로드다. 분류 수정과 이미지 처리기는 자기 행 하나만 잠그므로 서로 기다리며 멈추지
 *   않는다.
 * - 새 사진은 요청한 관리자가 올렸고 변환을 마쳤으며 미첨부 기한이 지나지 않은 업로드만 연결한다. 객체 키는 그대로 옮긴다.
 *   파일의 캐시 설정도 이미지 처리기가 저장한 값을 그대로 둔다(design/data-lifecycle.md "공용 장소 사진").
 * - 사진 URL은 저장한 트랜잭션 안에서 서명한다. 서명하지 못하면 저장도 되돌린다. 저장한 뒤 실패하면 관리자는 바뀌지 않은 줄 알고
 *   옛 버전으로 다시 보낸다.
 * - 좌표가 새로 정해지면 저장을 마친 뒤 행정구역을 확인한다([PlaceRegionConfirmation]).
 * - 감사 대상 작업이 아니다(policies/product-policy.md "감사 기록").
 */
@Service
class PlaceWriteService(
    private val savePlaces: SavePlacesPort,
    private val savePhotos: SavePlacePhotosPort,
    private val loadPlaces: LoadPlacesPort,
    private val photoUrls: SignPlacePhotoUrlsPort,
    private val regions: PlaceRegionConfirmation,
    private val transactions: TransactionPort,
    private val clock: Clock,
) : CreatePlaceUseCase,
    UpdatePlaceUseCase {
    override suspend fun create(command: CreatePlaceCommand): PlaceDetailResult {
        command.actor.requirePermission(AdminPermission.OPERATE)
        PlaceChangeRules.check(command.content, clock.instant())
        val placeId = UUID.randomUUID()
        val saved =
            transactions.inTransaction {
                val content = editingOf(command.content).create(command.content)
                val photos = photosOf(command.photos, emptyList(), command.actor.adminId)
                val now = clock.nowInMicros()
                savePlaces.insert(placeId, content, now)
                if (photos.isNotEmpty()) storePhotos(placeId, emptyList(), photos, command.photos, now)
                savedDetailOf(placeId)
            }
        return regions.confirm(saved)
    }

    override suspend fun update(command: UpdatePlaceCommand): PlaceDetailResult {
        command.actor.requirePermission(AdminPermission.OPERATE)
        PlaceChangeRules.check(command.changes, clock.instant())
        val (saved, moved) =
            transactions.inTransaction {
                val locked = savePlaces.lock(command.placeId) ?: throw PlaceNotFoundException()
                if (locked.version.toString() != command.expectedVersion) throw PlaceVersionConflictException()
                val updated = editingOf(command.changes).update(locked.content, command.changes)
                val photos = command.photos?.let { photosOf(it, locked.photos, command.actor.adminId) } ?: locked.photos
                // 잠금을 얻은 뒤의 시각을 쓴다. 그래야 수정 시각이 먼저 커밋한 수정보다 앞서지 않는다.
                val now = clock.nowInMicros()
                if (updated != locked.content || photos != locked.photos) savePlaces.update(command.placeId, locked.content, updated, now)
                if (photos != locked.photos) storePhotos(command.placeId, locked.photos, photos, command.photos.orEmpty(), now)
                savedDetailOf(command.placeId) to (updated.position != locked.content.position)
            }
        return if (moved) regions.confirm(saved) else saved
    }

    private suspend fun editingOf(changes: PlaceChanges): PlaceEditing =
        PlaceEditing(
            activeCategoryCodes =
                savePlaces.lockActiveCategories(changes.categoryCodes.orEmpty() + setOfNotNull(changes.primaryCategoryCode)),
            activeLabelCodes = savePlaces.lockActiveLabels(changes.labelCodes.orEmpty()),
        )

    /** [requested]대로 만든 사진 목록. 기존 사진은 ID와 출처를 유지하고, 새 사진은 업로드 행을 잠근 뒤 쓸 수 있는지 확인한다. */
    private suspend fun photosOf(
        requested: List<PlacePhotoInput>,
        current: List<PlacePhoto>,
        adminId: UUID,
    ): List<PlacePhoto> {
        val linked = current.associateBy { it.id }
        if (requested.any { it is PlacePhotoInput.Existing && it.photoId !in linked }) {
            throw PlaceInvalidException(listOf(FieldError("photos", "UNKNOWN_PHOTO")))
        }
        val uploads = savePhotos.lockUploads(requested.uploadIds()).associateBy { it.id }
        // 잠금을 기다리는 사이 기한이 지날 수 있어, 잠근 뒤의 시각으로 본다.
        val now = clock.instant()
        return requested.map { photo ->
            when (photo) {
                is PlacePhotoInput.Existing -> {
                    linked.getValue(photo.photoId)
                }

                is PlacePhotoInput.Upload -> {
                    val upload = uploads[photo.uploadId]
                    if (upload?.createdBy != adminId || upload.statusAt(now) != PlacePhotoUploadStatus.READY) {
                        throw PlacePhotoUploadUnavailableException()
                    }
                    val key = checkNotNull(upload.displayStorageKey) { "READY 업로드 ${upload.id} 에 표시용 객체 키가 없음" }
                    PlacePhoto(UUID.randomUUID(), key, photo.source)
                }
            }
        }
    }

    private suspend fun storePhotos(
        placeId: UUID,
        current: List<PlacePhoto>,
        updated: List<PlacePhoto>,
        requested: List<PlacePhotoInput>,
        at: Instant,
    ) {
        savePhotos.replace(placeId, current, updated, at)
        savePhotos.markAttached(requested.uploadIds())
    }

    private fun List<PlacePhotoInput>.uploadIds() = filterIsInstance<PlacePhotoInput.Upload>().map { it.uploadId }

    private suspend fun savedDetailOf(placeId: UUID): PlaceDetailResult =
        photoUrls.sign(checkNotNull(loadPlaces.detailOf(placeId)) { "저장한 장소 $placeId 를 읽지 못함" })
}
