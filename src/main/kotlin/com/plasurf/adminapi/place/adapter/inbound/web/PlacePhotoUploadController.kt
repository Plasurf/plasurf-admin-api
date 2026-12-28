package com.plasurf.adminapi.place.adapter.inbound.web

import com.plasurf.adminapi.place.application.port.inbound.GetPlacePhotoUploadQuery
import com.plasurf.adminapi.place.application.port.inbound.GetPlacePhotoUploadUseCase
import com.plasurf.adminapi.place.application.port.inbound.IssuePlacePhotoUploadCommand
import com.plasurf.adminapi.place.application.port.inbound.IssuePlacePhotoUploadUseCase
import com.plasurf.adminapi.place.application.port.inbound.IssuedPlacePhotoUpload
import com.plasurf.adminapi.place.application.port.inbound.PlacePhotoUploadResult
import com.plasurf.adminapi.place.domain.ImageInvalidException
import com.plasurf.adminapi.shared.auth.AuthenticatedAdmin
import com.plasurf.adminapi.shared.input.web.RequestBodyErrors
import com.plasurf.adminapi.shared.web.PRIVATE_NO_STORE
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.JsonNode
import java.math.BigInteger
import java.time.Instant
import java.util.UUID

/**
 * 공용 장소 사진 업로드. 근거: plasurf-docs design/api/admin.md "공용 장소 사진 업로드 주소 발급", "공용 장소 사진 처리 상태 조회",
 * design/api/README.md "이미지 업로드 공통 규약", openapi/admin/places.yaml
 */
@RestController
class PlacePhotoUploadController(
    private val issueUpload: IssuePlacePhotoUploadUseCase,
    private val getUpload: GetPlacePhotoUploadUseCase,
) {
    @PostMapping("/place-photo-uploads")
    suspend fun issue(
        @AuthenticationPrincipal admin: AuthenticatedAdmin,
        @RequestBody request: PlacePhotoUploadRequest,
    ): ResponseEntity<PlacePhotoUploadResponse> {
        val issued = issueUpload.issue(IssuePlacePhotoUploadCommand(admin, request.validContentType()))
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(PRIVATE_NO_STORE).body(PlacePhotoUploadResponse.from(issued))
    }

    @GetMapping("/place-photo-uploads/{uploadId}")
    suspend fun get(
        @AuthenticationPrincipal admin: AuthenticatedAdmin,
        @PathVariable uploadId: UUID,
    ): ResponseEntity<PlacePhotoStatusResponse> {
        val result = getUpload.get(GetPlacePhotoUploadQuery(admin, uploadId))
        return ResponseEntity.ok().cacheControl(PRIVATE_NO_STORE).body(PlacePhotoStatusResponse.from(result))
    }
}

/** OpenAPI: MediaUploadRequest */
data class PlacePhotoUploadRequest(
    val contentType: JsonNode?,
    val sizeBytes: JsonNode?,
) {
    /** 크기는 검사만 한다. 실제 파일 크기는 서명한 헤더로 저장소가, 변환할 때 이미지 처리기가 다시 확인한다. */
    fun validContentType(): String {
        val errors = RequestBodyErrors(::ImageInvalidException)
        val type = errors.string(contentType)
        if (type != null && type !in CONTENT_TYPES) errors.invalid<String>("contentType", "UNSUPPORTED_TYPE")
        // Long을 넘는 정수도 형식 오류가 아니라 상한 초과로 답하려고 BigInteger로 비교한다.
        val size = sizeBytes?.takeIf { it.isIntegralNumber }?.bigIntegerValue()?.takeIf { it.signum() > 0 }
        if (size == null) {
            errors.malformed<Unit>()
        } else if (size > MAX_SIZE) {
            errors.invalid<Unit>("sizeBytes", "TOO_LARGE")
        }
        errors.throwIfAny()
        return type!!
    }

    private companion object {
        val CONTENT_TYPES = setOf("image/jpeg", "image/png", "image/webp")
        val MAX_SIZE: BigInteger = BigInteger.valueOf(20_971_520)
    }
}

/** OpenAPI: AdminPlacePhotoUpload */
data class PlacePhotoUploadResponse(
    val uploadId: UUID,
    val status: String,
    val upload: UploadTargetResponse,
) {
    companion object {
        fun from(issued: IssuedPlacePhotoUpload) =
            PlacePhotoUploadResponse(
                uploadId = issued.uploadId,
                status = "pending",
                upload = UploadTargetResponse("PUT", issued.target.url, issued.target.headers, issued.target.expiresAt),
            )
    }
}

/** OpenAPI: UploadTarget */
data class UploadTargetResponse(
    val method: String,
    val url: String,
    val headers: Map<String, String>,
    val expiresAt: Instant,
)

/** OpenAPI: AdminPlacePhotoStatus */
data class PlacePhotoStatusResponse(
    val uploadId: UUID,
    val status: String,
    val errorCode: String?,
    val previewUrl: String?,
) {
    companion object {
        fun from(result: PlacePhotoUploadResult) =
            PlacePhotoStatusResponse(result.uploadId, result.status.name.lowercase(), result.errorCode, result.previewUrl)
    }
}
