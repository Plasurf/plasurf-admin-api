package com.plasurf.adminapi.shared.storage.gcs

import java.net.URLEncoder
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.HexFormat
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
        val timestamp = TIMESTAMP.format(at)
        val scope = "${timestamp.substringBefore('T')}/$LOCATION/$SERVICE/$REQUEST_TYPE"
        val path = "/$bucket/" + key.split('/').joinToString("/", transform = ::encode)
        // 헤더 이름은 소문자로, 이름 순서대로 서명한다.
        val signed = (headers.mapKeys { it.key.lowercase() } + ("host" to HOST)).toSortedMap()
        val signedNames = signed.keys.joinToString(";")
        // 이름 순서대로 둔다. 서명할 때 매개변수가 정렬돼 있어야 한다.
        val query =
            listOfNotNull(
                "X-Goog-Algorithm" to ALGORITHM,
                "X-Goog-Credential" to "$accessId/$scope",
                "X-Goog-Date" to timestamp,
                "X-Goog-Expires" to validity.toSeconds().toString(),
                "X-Goog-SignedHeaders" to signedNames,
                generation?.let { "generation" to it },
            ).joinToString("&") { (name, value) -> "$name=${encode(value)}" }
        val headerLines = signed.map { (name, value) -> "$name:$value\n" }.joinToString("")
        val request = listOf(method, path, query, headerLines, signedNames, "UNSIGNED-PAYLOAD").joinToString("\n")
        val stringToSign = listOf(ALGORITHM, timestamp, scope, hex(sha256(request))).joinToString("\n")
        val signingKey = scope.split('/').fold("GOOG4$secret".toByteArray(), ::hmac)
        return "https://$HOST$path?$query&X-Goog-Signature=${hex(hmac(signingKey, stringToSign))}"
    }

    private companion object {
        const val HOST = "storage.googleapis.com"
        const val ALGORITHM = "GOOG4-HMAC-SHA256"

        // Cloud Storage는 위치에 아무 값이나 받는다. 버킷 위치가 바뀌어도 영향이 없게 고정한다.
        const val LOCATION = "auto"
        const val SERVICE = "storage"
        const val REQUEST_TYPE = "goog4_request"
        val TIMESTAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)

        fun hmac(
            key: ByteArray,
            text: String,
        ): ByteArray = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, algorithm)) }.doFinal(text.toByteArray())

        fun sha256(text: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())

        fun hex(bytes: ByteArray): String = HexFormat.of().formatHex(bytes)

        /** RFC 3986 퍼센트 인코딩. [URLEncoder]는 폼 형식이라 다르게 나오는 세 문자를 고친다. */
        fun encode(value: String): String =
            URLEncoder
                .encode(value, Charsets.UTF_8)
                .replace("+", "%20")
                .replace("*", "%2A")
                .replace("%7E", "~")
    }
}
