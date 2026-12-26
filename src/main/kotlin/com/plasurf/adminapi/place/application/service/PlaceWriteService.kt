package com.plasurf.adminapi.place.application.service

import com.plasurf.adminapi.place.application.port.inbound.CreatePlaceCommand
import com.plasurf.adminapi.place.application.port.inbound.CreatePlaceUseCase
import com.plasurf.adminapi.place.application.port.inbound.PlaceDetailResult
import com.plasurf.adminapi.place.application.port.inbound.PlacePhotoInput
import com.plasurf.adminapi.place.application.port.inbound.UpdatePlaceCommand
import com.plasurf.adminapi.place.application.port.inbound.UpdatePlaceUseCase
import com.plasurf.adminapi.place.application.port.outbound.LoadPlacesPort
import com.plasurf.adminapi.place.application.port.outbound.SavePlacesPort
import com.plasurf.adminapi.place.application.port.outbound.SignPlacePhotoUrlsPort
import com.plasurf.adminapi.place.domain.PlaceChanges
import com.plasurf.adminapi.place.domain.PlaceEditing
import com.plasurf.adminapi.place.domain.PlaceInvalidException
import com.plasurf.adminapi.place.domain.PlaceNotFoundException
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
 * - 수정은 장소 행을 잠근 뒤 버전을 비교한다. 실제로 바뀐 값이 있을 때만 저장하고 버전을 올린다.
 * - 잠금 순서는 장소 → 카테고리 → 레이블이다. 분류 수정은 분류 행 하나만 잠그므로 서로 기다리며 멈추지 않는다.
 * - 감사 대상 작업이 아니다(policies/product-policy.md "감사 기록").
 *
 * CONTRACT-GAP(#102): 좌표로 행정구역을 조회하지 않는다. 등록하면 비워 두고, 좌표가 바뀌면 이전 좌표의 행정구역을 비운다.
 */
@Service
class PlaceWriteService(
    private val savePlaces: SavePlacesPort,
    private val loadPlaces: LoadPlacesPort,
    private val photoUrls: SignPlacePhotoUrlsPort,
    private val transactions: TransactionPort,
    private val clock: Clock,
) : CreatePlaceUseCase,
    UpdatePlaceUseCase {
    override suspend fun create(command: CreatePlaceCommand): PlaceDetailResult {
        command.actor.requirePermission(AdminPermission.OPERATE)
        val placeId = UUID.randomUUID()
        val place =
            transactions.inTransaction {
                val now = clock.nowInMicros()
                val content = editingOf(command.content, now).create(command.content)
                checkPhotos(command.photos, connected = emptyList())
                savePlaces.insert(placeId, content, now)
                savedDetailOf(placeId)
            }
        return photoUrls.sign(place)
    }

    override suspend fun update(command: UpdatePlaceCommand): PlaceDetailResult {
        command.actor.requirePermission(AdminPermission.OPERATE)
        val place =
            transactions.inTransaction {
                val locked = savePlaces.lock(command.placeId) ?: throw PlaceNotFoundException()
                if (locked.version.toString() != command.expectedVersion) throw PlaceVersionConflictException()
                // 잠금을 기다린 시간이 지난 뒤의 시각을 쓴다. 그래야 수정 시각이 먼저 커밋한 수정보다 앞서지 않는다.
                val now = clock.nowInMicros()
                val updated = editingOf(command.changes, now).update(locked.content, command.changes)
                command.photos?.let { checkPhotos(it, locked.photoIds) }
                if (updated != locked.content) savePlaces.update(command.placeId, locked.content, updated, now)
                savedDetailOf(command.placeId)
            }
        return photoUrls.sign(place)
    }

    private suspend fun editingOf(
        changes: PlaceChanges,
        now: Instant,
    ): PlaceEditing =
        PlaceEditing(
            activeCategoryCodes =
                savePlaces.lockActiveCategories(changes.categoryCodes.orEmpty() + setOfNotNull(changes.primaryCategoryCode)),
            activeLabelCodes = savePlaces.lockActiveLabels(changes.labelCodes.orEmpty()),
            now = now,
        )

    /**
     * 사진 업로드 API가 아직 없어 쓸 수 있는 업로드가 없다. 새 사진은 모두 "준비되지 않은 업로드"로 답한다.
     * CONTRACT-GAP(#99): 사진이 연결된 장소의 순서 변경과 제거는 파일 삭제 작업이 필요해 사진 업로드와 함께 구현한다.
     */
    private fun checkPhotos(
        photos: List<PlacePhotoInput>,
        connected: List<UUID>,
    ) {
        val existing = photos.filterIsInstance<PlacePhotoInput.Existing>().map { it.photoId }
        if (!connected.containsAll(existing)) throw PlaceInvalidException(listOf(FieldError("photos", "UNSUPPORTED_VALUE")))
        if (existing.size != photos.size) throw PlacePhotoUploadUnavailableException()
        check(existing == connected) { "장소 사진의 순서 변경과 제거를 아직 지원하지 않는다" }
    }

    private suspend fun savedDetailOf(placeId: UUID) = checkNotNull(loadPlaces.detailOf(placeId)) { "저장한 장소 $placeId 를 읽지 못함" }
}
