package com.plasurf.adminapi.shared.storage.gcs

import java.time.Duration
import java.time.Instant
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Cloud Storage HMAC 키로 V4 서명 URL을 만든다. 이 서버에서 계산하며 외부 호출이 없다.
 * 근거: plasurf-docs infrastructure/deployment.md "회원·관리자 API의 URL 서명"
 *
 * 서명 형식: https://docs.cloud.google.com/storage/docs/authentication/signatures
 *
 * @param secret 비밀값이다. 로그와 예외 메시지에 남기지 않는다
 */
class CloudStorageUrlSigner(
    private val accessId: String,
    private val secret: String,
) {
    /**
     * [bucket]의 객체 [key]를 [at]부터 [validity] 동안 읽을 수 있는 URL.
     *
     * @param generation 객체의 세대 번호. 있으면 그 버전만 열린다
     */
    fun readUrl(
        bucket: String,
        key: String,
        at: Instant,
        validity: Duration,
        generation: String? = null,
    ): String = sign("GET", bucket, key, emptyMap(), at, validity, generation)

    /**
     * [bucket]의 객체 [key]로 파일을 올릴 수 있는 `PUT` URL.
     *
     * @param headers 올리는 쪽이 같은 값으로 보내야 하는 헤더. 서명에 넣는다
     */
    fun uploadUrl(
        bucket: String,
        key: String,
        headers: Map<String, String>,
        at: Instant,
        validity: Duration,
    ): String = sign("PUT", bucket, key, headers, at, validity)

    private fun sign(
        method: String,
        bucket: String,
        key: String,
        headers: Map<String, String>,
        at: Instant,
        validity: Duration,
        generation: String? = null,
    ): String {
        val unsigned = UnsignedCloudStorageUrl.of(ALGORITHM, accessId, method, bucket, key, headers, at, validity, generation)
        val signingKey = unsigned.scope.split('/').fold("GOOG4$secret".toByteArray(), ::hmac)
        return unsigned.signedWith(hmac(signingKey, unsigned.stringToSign))
    }

    private companion object {
        const val ALGORITHM = "GOOG4-HMAC-SHA256"

        fun hmac(
            key: ByteArray,
            text: String,
        ): ByteArray = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, algorithm)) }.doFinal(text.toByteArray())
    }
}
