package com.plasurf.adminapi.moderation.adapter.outbound.storage

import com.plasurf.adminapi.moderation.domain.SnapshotPhoto
import com.plasurf.adminapi.shared.storage.gcs.CloudStorageUrlSigner
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

// 기대값은 Cloud Storage 문서의 V4 서명 식을 Python 표준 라이브러리로 따로 계산한 것이다.
// https://docs.cloud.google.com/storage/docs/authentication/signatures
class CloudStorageEvidencePhotoUrlAdapterTest {
    private val clock = Clock.fixed(Instant.parse("2026-12-28T01:02:03.987Z"), ZoneOffset.UTC)
    private val adapter =
        CloudStorageEvidencePhotoUrlAdapter(CloudStorageUrlSigner("GOOGTESTACCESSID", "test-secret"), "plasurf-evidence", clock)

    @Test
    @DisplayName("evidence 버킷의 사본을 지금부터 2분간 여는 V4 서명 URL을 만들고, 객체 버전이 있으면 그 버전도 서명한다")
    fun signsStoredVersion() {
        assertThat(urlOf(version = "1735347723000001"))
            .isEqualTo(
                "$SIGNED_PART&generation=1735347723000001&X-Goog-Signature=290a2760e9e0cb600b833c62db2badf2486f80ab8775c303291a8b6a032f12bc",
            )
        assertThat(urlOf(version = null))
            .isEqualTo("$SIGNED_PART&X-Goog-Signature=d522ff0ce43e659d5a9c67c1f0b1c7b19c8a61f3fb3b6c1cd7ee9a24902f05dd")
    }

    @Test
    @DisplayName("서명 키가 없으면 실패하고, 객체 키를 예외 메시지에 남기지 않는다")
    fun failsWithoutKeys() {
        assertThatThrownBy { runBlocking { UnavailableEvidencePhotoUrlAdapter().urlOf(photo("1")) } }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageNotContaining("reports/")
    }

    private fun urlOf(version: String?) = runBlocking { adapter.urlOf(photo(version)) }

    private fun photo(version: String?) = SnapshotPhoto(UUID.randomUUID(), "reports/a/b.webp", version)

    private companion object {
        const val SIGNED_PART =
            "https://storage.googleapis.com/plasurf-evidence/reports/a/b.webp?X-Goog-Algorithm=GOOG4-HMAC-SHA256" +
                "&X-Goog-Credential=GOOGTESTACCESSID%2F20261228%2Fauto%2Fstorage%2Fgoog4_request" +
                "&X-Goog-Date=20261228T010203Z&X-Goog-Expires=120&X-Goog-SignedHeaders=host"
    }
}
