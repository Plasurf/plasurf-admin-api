package com.plasurf.adminapi.place.adapter.outbound.storage

import com.plasurf.adminapi.place.application.port.outbound.SignPlacePhotoUrlsPort
import com.plasurf.adminapi.shared.storage.gcs.CloudStorageUrlSigner
import java.time.Clock
import java.time.Duration

/** 표시용 사진이 있는 `media` 버킷의 서명 URL을 발급한다. */
class CloudStoragePlacePhotoUrlAdapter(
    private val signer: CloudStorageUrlSigner,
    private val mediaBucket: String,
    private val clock: Clock,
) : SignPlacePhotoUrlsPort {
    override suspend fun urlsOf(storageKeys: Collection<String>): Map<String, String> {
        val now = clock.instant()
        return storageKeys.associateWith { signer.readUrl(mediaBucket, it, now, VALIDITY) }
    }

    private companion object {
        // 근거: plasurf-docs design/data-lifecycle.md "열람과 서명 URL"
        val VALIDITY: Duration = Duration.ofMinutes(5)
    }
}
