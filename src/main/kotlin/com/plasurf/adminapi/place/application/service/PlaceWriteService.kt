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
import com.plasurf.adminapi.place.domain.PlaceChangeRules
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
import java.util.UUID

/**
 * 공용 장소 등록과 수정. 근거: plasurf-docs design/api/admin.md "공용 장소 등록", "공용 장소 수정", design/data-model.md `places`
 *
 * - 둘 다 SUPERADMIN(`OPERATE`)이 필요하고, 권한을 대상 존재 확인보다 먼저 본다.
 * - 요청 본문만으로 알 수 있는 값 오류는 장소를 찾기 전에 알린다.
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
        PlaceChangeRules.check(command.content, clock.instant())
        val placeId = UUID.randomUUID()
        val place =
            transactions.inTransaction {
                val content = editingOf(command.content).create(command.content)
                checkPhotos(command.photos)
                savePlaces.insert(placeId, content, clock.nowInMicros())
                savedDetailOf(placeId)
            }
        return photoUrls.sign(place)
    }

    override suspend fun update(command: UpdatePlaceCommand): PlaceDetailResult {
        command.actor.requirePermission(AdminPermission.OPERATE)
        PlaceChangeRules.check(command.changes, clock.instant())
        val place =
            transactions.inTransaction {
                val locked = savePlaces.lock(command.placeId) ?: throw PlaceNotFoundException()
                if (locked.version.toString() != command.expectedVersion) throw PlaceVersionConflictException()
                // CONTRACT-GAP(#99): 사진 URL을 서명할 수 없어 사진이 있는 장소는 응답을 만들지 못한다. 저장한 뒤 실패하면 관리자는 바뀌지
                // 않은 줄 알고 옛 버전으로 다시 보내므로, 저장하기 전에 실패한다.
                check(!locked.hasPhotos) { "사진이 연결된 장소의 수정을 아직 지원하지 않는다: ${command.placeId}" }
                val updated = editingOf(command.changes).update(locked.content, command.changes)
                command.photos?.let(::checkPhotos)
                // 잠금을 얻은 뒤의 시각을 쓴다. 그래야 수정 시각이 먼저 커밋한 수정보다 앞서지 않는다.
                if (updated != locked.content) savePlaces.update(command.placeId, locked.content, updated, clock.nowInMicros())
                savedDetailOf(command.placeId)
            }
        return photoUrls.sign(place)
    }

    private suspend fun editingOf(changes: PlaceChanges): PlaceEditing =
        PlaceEditing(
            activeCategoryCodes =
                savePlaces.lockActiveCategories(changes.categoryCodes.orEmpty() + setOfNotNull(changes.primaryCategoryCode)),
            activeLabelCodes = savePlaces.lockActiveLabels(changes.labelCodes.orEmpty()),
        )

    /** 사진 업로드 API가 아직 없어 쓸 수 있는 업로드도, 장소에 연결된 사진도 없다. 새 사진은 모두 "준비되지 않은 업로드"로 답한다. */
    private fun checkPhotos(photos: List<PlacePhotoInput>) {
        if (photos.any { it is PlacePhotoInput.Existing }) {
            throw PlaceInvalidException(listOf(FieldError("photos", "UNKNOWN_PHOTO")))
        }
        if (photos.isNotEmpty()) throw PlacePhotoUploadUnavailableException()
    }

    private suspend fun savedDetailOf(placeId: UUID) = checkNotNull(loadPlaces.detailOf(placeId)) { "저장한 장소 $placeId 를 읽지 못함" }
}
