package com.plasurf.adminapi.moderation.adapter.outbound.storage

import com.plasurf.adminapi.moderation.domain.SnapshotPhoto
import com.plasurf.adminapi.shared.storage.gcs.CloudStorageAccountUrlSigner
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
    private val signed = mutableListOf<String>()
    private val signer =
        CloudStorageAccountUrlSigner("evidence-signer@plasurf-test.iam.gserviceaccount.com") {
            signed += it.decodeToString()
            byteArrayOf(0x01, 0xAB.toByte(), 0xFF.toByte())
        }
    private val adapter = CloudStorageEvidencePhotoUrlAdapter(signer, "plasurf-evidence", clock)

    @Test
    @DisplayName("evidence 버킷의 사본을 지금부터 2분간 여는 URL을 서비스 계정으로 서명하고, 객체 버전이 있으면 그 버전도 서명한다")
    fun signsStoredVersion() {
        assertThat(urlOf(version = "1735347723000001")).isEqualTo("$UNSIGNED&generation=1735347723000001&X-Goog-Signature=01abff")
        assertThat(urlOf(version = null)).isEqualTo("$UNSIGNED&X-Goog-Signature=01abff")

        assertThat(signed).containsExactly(
            "$SIGNED_HEAD\nf76ab944af20c13490652680f5b89ab9bcff3261954ff93f8faee454e286b58a",
            "$SIGNED_HEAD\n0f2302dca9f86395ee61fd2bf3f0a51b2abbf7fdc77a74e40caa9994430082ab",
        )
    }

    @Test
    @DisplayName("서명 계정이 없으면 실패하고, 객체 키를 예외 메시지에 남기지 않는다")
    fun failsWithoutSigner() {
        assertThatThrownBy { runBlocking { UnavailableEvidencePhotoUrlAdapter().urlOf(photo("1")) } }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageNotContaining("reports/")
    }

    private fun urlOf(version: String?) = runBlocking { adapter.urlOf(photo(version)) }

    private fun photo(version: String?) = SnapshotPhoto(UUID.randomUUID(), "reports/a/b.webp", version)

    private companion object {
        const val SIGNED_HEAD = "GOOG4-RSA-SHA256\n20261228T010203Z\n20261228/auto/storage/goog4_request"
        const val UNSIGNED =
            "https://storage.googleapis.com/plasurf-evidence/reports/a/b.webp?X-Goog-Algorithm=GOOG4-RSA-SHA256" +
                "&X-Goog-Credential=evidence-signer%40plasurf-test.iam.gserviceaccount.com%2F20261228%2Fauto%2Fstorage%2Fgoog4_request" +
                "&X-Goog-Date=20261228T010203Z&X-Goog-Expires=120&X-Goog-SignedHeaders=host"
    }
}
