package com.plasurf.adminapi.place.adapter.outbound.storage

import com.plasurf.adminapi.shared.storage.gcs.CloudStorageUrlSigner
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

// 기대값은 Cloud Storage 문서의 V4 서명 식을 Python 표준 라이브러리로 따로 계산한 것이다.
// https://docs.cloud.google.com/storage/docs/authentication/signatures
class CloudStoragePlacePhotoUrlAdapterTest {
    private val clock = Clock.fixed(Instant.parse("2026-12-28T01:02:03.987Z"), ZoneOffset.UTC)
    private val adapter = CloudStoragePlacePhotoUrlAdapter(CloudStorageUrlSigner("GOOGTESTACCESSID", "test-secret"), "plasurf-media", clock)

    @Test
    @DisplayName("media 버킷의 객체마다 지금부터 5분간 유효한 V4 서명 URL을 만들고, 키의 특수 문자는 /만 남기고 인코딩한다")
    fun signsEachKey() {
        val plain = "places/a.webp"
        val special = "places/가 +*~&?.webp"

        val urls = runBlocking { adapter.urlsOf(listOf(plain, special)) }

        assertThat(urls).isEqualTo(
            mapOf(
                plain to signed("places/a.webp", "0a37adf6cff5a211de871fc5c5654d4dffa18b02d825cc756413891f8bf7d6e2"),
                special to
                    signed("places/%EA%B0%80%20%2B%2A~%26%3F.webp", "88cb7b8522e78b33734448c7212a9b3c5aaa30f8ac1f4553a036c3070952e155"),
            ),
        )
    }

    private fun signed(
        path: String,
        signature: String,
    ) = "https://storage.googleapis.com/plasurf-media/$path?X-Goog-Algorithm=GOOG4-HMAC-SHA256" +
        "&X-Goog-Credential=GOOGTESTACCESSID%2F20261228%2Fauto%2Fstorage%2Fgoog4_request" +
        "&X-Goog-Date=20261228T010203Z&X-Goog-Expires=300&X-Goog-SignedHeaders=host&X-Goog-Signature=$signature"
}
