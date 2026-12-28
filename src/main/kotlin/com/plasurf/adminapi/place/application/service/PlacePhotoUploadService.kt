package com.plasurf.adminapi.place.application.service

import com.plasurf.adminapi.place.application.port.inbound.GetPlacePhotoUploadQuery
import com.plasurf.adminapi.place.application.port.inbound.GetPlacePhotoUploadUseCase
import com.plasurf.adminapi.place.application.port.inbound.IssuePlacePhotoUploadCommand
import com.plasurf.adminapi.place.application.port.inbound.IssuePlacePhotoUploadUseCase
import com.plasurf.adminapi.place.application.port.inbound.IssuedPlacePhotoUpload
import com.plasurf.adminapi.place.application.port.inbound.PlacePhotoUploadResult
import com.plasurf.adminapi.place.application.port.outbound.IssuePlacePhotoUploadUrlPort
import com.plasurf.adminapi.place.application.port.outbound.LoadPlacePhotoUploadPort
import com.plasurf.adminapi.place.application.port.outbound.NewPlacePhotoUpload
import com.plasurf.adminapi.place.application.port.outbound.SavePlacePhotoUploadPort
import com.plasurf.adminapi.place.application.port.outbound.SignPlacePhotoUrlsPort
import com.plasurf.adminapi.place.domain.PlacePhotoUpload
import com.plasurf.adminapi.place.domain.PlacePhotoUploadNotFoundException
import com.plasurf.adminapi.place.domain.PlacePhotoUploadStatus
import com.plasurf.adminapi.shared.auth.AdminPermission
import com.plasurf.adminapi.shared.persistence.TransactionPort
import com.plasurf.adminapi.shared.time.nowInMicros
import org.springframework.stereotype.Service
import java.time.Clock
import java.util.UUID

/**
 * 공용 장소 사진의 업로드 주소 발급과 처리 상태 조회. 근거: plasurf-docs design/api/admin.md "공용 장소 사진 업로드 주소 발급",
 * "공용 장소 사진 처리 상태 조회"
 *
 * - 둘 다 SUPERADMIN(`OPERATE`)이 필요하고, 권한을 대상 존재 확인보다 먼저 본다.
 * - 파일은 브라우저가 저장소에 직접 올리고, 변환과 상태 변경은 이미지 처리기가 한다.
 * - 주소를 먼저 발급하고 행을 저장한다. 발급하지 못하면 쓸 수 없는 행을 남기지 않는다.
 */
@Service
class PlacePhotoUploadService(
    private val uploadUrls: IssuePlacePhotoUploadUrlPort,
    private val photoUrls: SignPlacePhotoUrlsPort,
    private val saveUploads: SavePlacePhotoUploadPort,
    private val loadUploads: LoadPlacePhotoUploadPort,
    private val transactions: TransactionPort,
    private val clock: Clock,
) : IssuePlacePhotoUploadUseCase,
    GetPlacePhotoUploadUseCase {
    override suspend fun issue(command: IssuePlacePhotoUploadCommand): IssuedPlacePhotoUpload {
        command.actor.requirePermission(AdminPermission.OPERATE)
        val id = UUID.randomUUID()
        val sourceKey = PlacePhotoUpload.sourceKeyOf(id)
        val target = uploadUrls.issue(sourceKey, command.contentType)
        transactions.inTransaction {
            saveUploads.insert(
                NewPlacePhotoUpload(
                    id = id,
                    createdBy = command.actor.adminId,
                    sourceStorageKey = sourceKey,
                    displayStorageKey = PlacePhotoUpload.displayKeyOf(id),
                    uploadExpiresAt = target.expiresAt,
                    createdAt = clock.nowInMicros(),
                ),
            )
        }
        return IssuedPlacePhotoUpload(id, target.url, target.headers, target.expiresAt)
    }

    override suspend fun get(query: GetPlacePhotoUploadQuery): PlacePhotoUploadResult {
        query.actor.requirePermission(AdminPermission.OPERATE)
        val upload =
            transactions.inTransaction { loadUploads.find(query.uploadId) }?.takeIf { it.createdBy == query.actor.adminId }
                ?: throw PlacePhotoUploadNotFoundException()
        val status = upload.statusAt(clock.instant())
        return PlacePhotoUploadResult(
            uploadId = upload.id,
            status = status,
            errorCode = upload.errorCode.takeIf { status == PlacePhotoUploadStatus.FAILED },
            previewUrl = if (status == PlacePhotoUploadStatus.READY) previewUrlOf(upload) else null,
        )
    }

    private suspend fun previewUrlOf(upload: PlacePhotoUpload): String {
        val key = checkNotNull(upload.displayStorageKey) { "READY 업로드 ${upload.id} 에 표시용 객체 키가 없음" }
        return photoUrls.urlsOf(listOf(key)).getValue(key)
    }
}
