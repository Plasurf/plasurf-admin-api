package com.plasurf.adminapi.place.adapter.outbound.persistence

import com.plasurf.adminapi.place.application.port.outbound.SavePlacePhotosPort
import com.plasurf.adminapi.place.domain.PlacePhoto
import com.plasurf.adminapi.place.domain.PlacePhotoUpload
import com.plasurf.adminapi.place.domain.PlacePhotoUploadStatus
import com.plasurf.adminapi.shared.time.toUtcOffset
import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.r2dbc.deleteWhere
import org.jetbrains.exposed.v1.r2dbc.insert
import org.jetbrains.exposed.v1.r2dbc.selectAll
import org.jetbrains.exposed.v1.r2dbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.r2dbc.update
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.UUID

/** 장소의 사진 연결 쓰기. 근거: plasurf-docs design/data-model.md `place_photos`, `media_deletion_jobs` */
@Component
class PlacePhotoWritePersistenceAdapter : SavePlacePhotosPort {
    // 같은 업로드들을 다른 순서로 보낸 요청끼리 서로 기다리며 멈추지 않게 ID 순서로 잠근다.
    override suspend fun lockUploads(uploadIds: Collection<UUID>): List<PlacePhotoUpload> {
        if (uploadIds.isEmpty()) return emptyList()
        return PlacePhotoUploadsTable
            .selectAll()
            .where { PlacePhotoUploadsTable.id inList uploadIds }
            .orderBy(PlacePhotoUploadsTable.id to SortOrder.ASC)
            .forUpdate()
            .toList()
            .map { it.toPlacePhotoUpload() }
    }

    override suspend fun markAttached(uploadIds: Collection<UUID>) {
        if (uploadIds.isEmpty()) return
        val count =
            PlacePhotoUploadsTable.update({ PlacePhotoUploadsTable.id inList uploadIds }) {
                it[status] = PlacePhotoUploadStatus.ATTACHED.name
                it[displayStorageKey] = null
            }
        // 잠근 채 방금 읽은 행이라 없을 수 없다. 어긋나면 커밋하지 않고 실패한다.
        check(count == uploadIds.size) { "사진 업로드를 소비하지 못함: ${uploadIds.size}건 중 ${count}건" }
    }

    override suspend fun replace(
        placeId: UUID,
        current: List<PlacePhoto>,
        updated: List<PlacePhoto>,
        at: Instant,
    ) {
        val keptIds = updated.map { it.id }.toSet()
        val removed = current.filter { it.id !in keptIds }
        if (removed.isNotEmpty()) {
            PlacePhotosTable.deleteWhere { PlacePhotosTable.id inList removed.map { it.id } }
            removed.forEach { queueDeletion(it.storageKey, at) }
        }
        // 순서를 맞바꾸는 도중에는 순번이 겹친다. 이 고유 제약만 커밋할 때 검사한다.
        TransactionManager.current().exec("SET CONSTRAINTS uq_place_photos_position DEFERRED")
        updated.forEachIndexed { index, photo ->
            val order = (index + 1).toShort()
            if (current.any { it.id == photo.id }) {
                PlacePhotosTable.update({ PlacePhotosTable.id eq photo.id }) { it[position] = order }
            } else {
                PlacePhotosTable.insert {
                    it[id] = photo.id
                    it[PlacePhotosTable.placeId] = placeId
                    it[position] = order
                    it[storageKey] = photo.storageKey
                    it[photoSource] = photo.source
                    it[createdAt] = at.toUtcOffset()
                }
            }
        }
    }

    // 공용 장소 사진이라 소유 프로필은 비운다. 연결된 사진은 표시용 파일이라 media 버킷에 있다. 실제 삭제는 worker가 하며,
    // 버킷이 빈 작업은 처리하지 않는다.
    private suspend fun queueDeletion(
        key: String,
        at: Instant,
    ) {
        MediaDeletionJobsTable.insert {
            it[id] = UUID.randomUUID()
            it[bucketCode] = "media"
            it[objectKey] = key
            it[status] = "QUEUED"
            it[attemptCount] = 0
            it[createdAt] = at.toUtcOffset()
            it[updatedAt] = at.toUtcOffset()
        }
    }
}
