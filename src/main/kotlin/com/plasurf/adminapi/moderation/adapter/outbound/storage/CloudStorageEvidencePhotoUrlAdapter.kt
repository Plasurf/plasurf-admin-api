package com.plasurf.adminapi.moderation.adapter.outbound.storage

import com.plasurf.adminapi.moderation.application.port.outbound.SignEvidencePhotoUrlPort
import com.plasurf.adminapi.moderation.domain.SnapshotPhoto
import com.plasurf.adminapi.shared.storage.gcs.CloudStorageAccountUrlSigner
import java.time.Clock
import java.time.Duration

/** 증빙 사본이 있는 `evidence` 버킷의 서명 URL을 발급한다. */
class CloudStorageEvidencePhotoUrlAdapter(
    private val signer: CloudStorageAccountUrlSigner,
    private val evidenceBucket: String,
    private val clock: Clock,
) : SignEvidencePhotoUrlPort {
    override suspend fun urlOf(photo: SnapshotPhoto): String =
        signer.readUrl(evidenceBucket, photo.objectKey, clock.instant(), VALIDITY, generation = photo.objectVersion)

    private companion object {
        // 근거: plasurf-docs design/data-lifecycle.md "열람과 서명 URL"
        val VALIDITY: Duration = Duration.ofMinutes(2)
    }
}
