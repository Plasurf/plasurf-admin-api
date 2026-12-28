package com.plasurf.adminapi.place.domain

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

class PlacePhotoUploadTest {
    private val now = Instant.parse("2026-12-28T00:00:00Z")

    private fun statusOf(
        status: PlacePhotoUploadStatus,
        expiresAt: Instant?,
    ) = PlacePhotoUpload(UUID.randomUUID(), UUID.randomUUID(), status, "places/a.webp", null, expiresAt).statusAt(now)

    @Test
    @DisplayName("변환을 마친 사진은 미첨부 기한이 되는 순간부터 DELETING이고, 다른 상태는 기한과 관계없이 그대로다")
    fun expiresUnattachedPhoto() {
        assertThat(statusOf(PlacePhotoUploadStatus.READY, now.plusNanos(1000))).isEqualTo(PlacePhotoUploadStatus.READY)
        assertThat(statusOf(PlacePhotoUploadStatus.READY, now)).isEqualTo(PlacePhotoUploadStatus.DELETING)
        (PlacePhotoUploadStatus.entries - PlacePhotoUploadStatus.READY).forEach {
            assertThat(statusOf(it, now.minusSeconds(1))).isEqualTo(it)
            assertThat(statusOf(it, null)).isEqualTo(it)
        }
    }
}
