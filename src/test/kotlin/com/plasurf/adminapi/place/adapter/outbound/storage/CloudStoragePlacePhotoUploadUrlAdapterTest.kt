package com.plasurf.adminapi.place.adapter.outbound.storage

import com.plasurf.adminapi.place.application.port.outbound.PhotoUploadTarget
import com.plasurf.adminapi.shared.storage.gcs.CloudStorageUrlSigner
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

// 기대값은 Cloud Storage 문서의 V4 서명 식을 Python 표준 라이브러리로 따로 계산한 것이다.
// https://docs.cloud.google.com/storage/docs/authentication/signatures
class CloudStoragePlacePhotoUploadUrlAdapterTest {
    private val clock = Clock.fixed(Instant.parse("2026-12-28T01:02:03.987Z"), ZoneOffset.UTC)
    private val signer = CloudStorageUrlSigner("GOOGTESTACCESSID", "test-secret")

    @Test
    @DisplayName("uploads 버킷에 올릴 10분짜리 PUT 주소를 만들고, 형식과 크기 범위 헤더를 서명에 넣어 함께 돌려준다")
    fun signsUpload() {
        val key = "places/0197a000-0000-7000-8000-000000000001"

        val target = runBlocking { CloudStoragePlacePhotoUploadUrlAdapter(signer, "plasurf-uploads", clock).issue(key, "image/png") }

        assertThat(target).isEqualTo(
            PhotoUploadTarget(
                url =
                    "https://storage.googleapis.com/plasurf-uploads/$key?X-Goog-Algorithm=GOOG4-HMAC-SHA256" +
                        "&X-Goog-Credential=GOOGTESTACCESSID%2F20261228%2Fauto%2Fstorage%2Fgoog4_request" +
                        "&X-Goog-Date=20261228T010203Z&X-Goog-Expires=600" +
                        "&X-Goog-SignedHeaders=content-type%3Bhost%3Bx-goog-content-length-range" +
                        "&X-Goog-Signature=d3e9cc27a6767197d8788626efa2543511aabd1158d01450f1e7f9ee2a82dad2",
                headers = mapOf("Content-Type" to "image/png", "x-goog-content-length-range" to "1,20971520"),
                expiresAt = Instant.parse("2026-12-28T01:12:03Z"),
            ),
        )
    }

    @Test
    @DisplayName("서명 키가 없으면 올릴 수 없는 주소를 주지 않고 실패한다")
    fun failsWithoutKey() {
        assertThatThrownBy { runBlocking { UnavailablePlacePhotoUploadUrlAdapter().issue("places/a", "image/png") } }
            .isInstanceOf(IllegalStateException::class.java)
    }
}
