package com.plasurf.adminapi.place.adapter.outbound.persistence

import com.plasurf.adminapi.place.application.port.outbound.LoadPlacePhotoUploadPort
import com.plasurf.adminapi.place.application.port.outbound.NewPlacePhotoUpload
import com.plasurf.adminapi.place.application.port.outbound.SavePlacePhotoUploadPort
import com.plasurf.adminapi.place.domain.PlacePhotoUpload
import com.plasurf.adminapi.place.domain.PlacePhotoUploadStatus
import com.plasurf.adminapi.shared.time.toUtcOffset
import kotlinx.coroutines.flow.firstOrNull
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.r2dbc.insert
import org.jetbrains.exposed.v1.r2dbc.selectAll
import org.springframework.stereotype.Component
import java.util.UUID

/** 장소 사진 업로드의 저장과 읽기. 호출하는 유스케이스가 연 트랜잭션 안에서 돈다. */
@Component
class PlacePhotoUploadPersistenceAdapter :
    SavePlacePhotoUploadPort,
    LoadPlacePhotoUploadPort {
    override suspend fun insert(upload: NewPlacePhotoUpload) {
        PlacePhotoUploadsTable.insert {
            it[id] = upload.id
            it[createdByAdminId] = upload.createdBy
            it[status] = PlacePhotoUploadStatus.PENDING.name
            it[sourceStorageKey] = upload.sourceStorageKey
            it[displayStorageKey] = upload.displayStorageKey
            it[uploadExpiresAt] = upload.uploadExpiresAt.toUtcOffset()
            it[createdAt] = upload.createdAt.toUtcOffset()
        }
    }

    override suspend fun find(uploadId: UUID): PlacePhotoUpload? =
        PlacePhotoUploadsTable
            .selectAll()
            .where { PlacePhotoUploadsTable.id eq uploadId }
            .firstOrNull()
            ?.let { row ->
                PlacePhotoUpload(
                    id = row[PlacePhotoUploadsTable.id],
                    createdBy = row[PlacePhotoUploadsTable.createdByAdminId],
                    status = PlacePhotoUploadStatus.valueOf(row[PlacePhotoUploadsTable.status]),
                    displayStorageKey = row[PlacePhotoUploadsTable.displayStorageKey],
                    errorCode = row[PlacePhotoUploadsTable.errorCode],
                    unattachedExpiresAt = row[PlacePhotoUploadsTable.unattachedExpiresAt]?.toInstant(),
                )
            }
}
