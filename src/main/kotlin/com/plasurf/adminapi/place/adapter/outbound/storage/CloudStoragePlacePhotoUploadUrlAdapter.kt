package com.plasurf.adminapi.place.adapter.outbound.storage

import com.plasurf.adminapi.place.application.port.outbound.IssuePlacePhotoUploadUrlPort
import com.plasurf.adminapi.place.application.port.outbound.PhotoUploadTarget
import com.plasurf.adminapi.shared.storage.gcs.CloudStorageUrlSigner
import java.time.Clock
import java.time.Duration
import java.time.temporal.ChronoUnit

/** 원본을 올릴 `uploads` 버킷의 서명 URL을 발급한다. */
class CloudStoragePlacePhotoUploadUrlAdapter(
    private val signer: CloudStorageUrlSigner,
    private val uploadsBucket: String,
    private val clock: Clock,
) : IssuePlacePhotoUploadUrlPort {
    override suspend fun issue(
        storageKey: String,
        contentType: String,
    ): PhotoUploadTarget {
        // 서명의 시각은 초 단위다. 응답과 DB의 만료 시각이 실제 만료보다 늦지 않게 같은 단위로 자른다.
        val now = clock.instant().truncatedTo(ChronoUnit.SECONDS)
        val headers = mapOf("Content-Type" to contentType, "x-goog-content-length-range" to SIZE_RANGE)
        return PhotoUploadTarget(signer.uploadUrl(uploadsBucket, storageKey, headers, now, VALIDITY), headers, now.plus(VALIDITY))
    }

    private companion object {
        // 근거: plasurf-docs design/data-lifecycle.md "업로드와 변환"
        val VALIDITY: Duration = Duration.ofMinutes(10)

        // 근거: plasurf-docs design/api/README.md "이미지 업로드 공통 규약"
        const val SIZE_RANGE = "1,20971520"
    }
}
