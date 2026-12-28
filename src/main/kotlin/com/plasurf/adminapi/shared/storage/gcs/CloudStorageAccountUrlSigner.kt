package com.plasurf.adminapi.shared.storage.gcs

import java.time.Duration
import java.time.Instant

/**
 * 서비스 계정의 RSA 서명으로 V4 서명 URL을 만든다. URL은 [serviceAccount]의 권한으로 열린다.
 * 근거: plasurf-docs infrastructure/deployment.md "신고 증빙 사진의 URL 서명"
 *
 * @param blobs [serviceAccount]의 키로 서명하는 쪽
 */
class CloudStorageAccountUrlSigner(
    private val serviceAccount: String,
    private val blobs: BlobSigner,
) {
    /**
     * [bucket]의 객체 [key]를 [at]부터 [validity] 동안 읽을 수 있는 URL. 서명하지 못하면 예외를 던진다.
     *
     * @param generation 객체의 세대 번호. 있으면 그 버전만 열린다
     */
    suspend fun readUrl(
        bucket: String,
        key: String,
        at: Instant,
        validity: Duration,
        generation: String? = null,
    ): String {
        val unsigned =
            UnsignedCloudStorageUrl.of(ALGORITHM, serviceAccount, "GET", bucket, key, headers = emptyMap(), at, validity, generation)
        return unsigned.signedWith(blobs.sign(unsigned.stringToSign.toByteArray()))
    }

    private companion object {
        const val ALGORITHM = "GOOG4-RSA-SHA256"
    }
}
