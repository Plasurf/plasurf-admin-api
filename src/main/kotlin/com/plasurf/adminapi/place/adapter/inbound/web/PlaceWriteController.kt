package com.plasurf.adminapi.place.adapter.inbound.web

import com.plasurf.adminapi.place.application.port.inbound.CreatePlaceCommand
import com.plasurf.adminapi.place.application.port.inbound.CreatePlaceUseCase
import com.plasurf.adminapi.place.application.port.inbound.UpdatePlaceCommand
import com.plasurf.adminapi.place.application.port.inbound.UpdatePlaceUseCase
import com.plasurf.adminapi.shared.auth.AuthenticatedAdmin
import com.plasurf.adminapi.shared.web.PRIVATE_NO_STORE
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * 공용 장소 등록과 수정. 근거: plasurf-docs design/api/admin.md "공용 장소 등록", "공용 장소 수정", openapi/admin/places.yaml
 *
 * 본문은 [PlaceInput]이 검사하고, 권한·버전·분류 상태는 유스케이스가 판정한다. `Origin` 검사는 보안 체인의
 * `OriginVerificationFilter`가 한다.
 */
@RestController
class PlaceWriteController(
    private val createPlace: CreatePlaceUseCase,
    private val updatePlace: UpdatePlaceUseCase,
) {
    @PostMapping("/places")
    suspend fun create(
        @AuthenticationPrincipal admin: AuthenticatedAdmin,
        @RequestBody request: CreatePlaceRequest,
    ): ResponseEntity<AdminPlaceResponse> {
        val input = PlaceInput()
        val content = input.changes(request, creating = true)
        val photos = input.photos(request.photos, creating = true)
        input.throwIfAny()
        val result = createPlace.create(CreatePlaceCommand(admin, content, photos.orEmpty()))
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(PRIVATE_NO_STORE).body(AdminPlaceResponse.from(result))
    }

    @PatchMapping("/places/{placeId}")
    suspend fun update(
        @AuthenticationPrincipal admin: AuthenticatedAdmin,
        @PathVariable placeId: UUID,
        @RequestBody request: UpdatePlaceRequest,
    ): ResponseEntity<AdminPlaceResponse> {
        val input = PlaceInput()
        val expectedVersion = input.expectedVersion(request.expectedVersion)
        val changes = input.changes(request, creating = false)
        val photos = input.photos(request.photos, creating = false)
        input.throwIfAny()
        val result = updatePlace.update(UpdatePlaceCommand(admin, placeId, expectedVersion!!, changes, photos))
        return ResponseEntity.ok().cacheControl(PRIVATE_NO_STORE).body(AdminPlaceResponse.from(result))
    }
}
