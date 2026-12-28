package com.plasurf.adminapi.shared.storage.gcs

import java.net.URLEncoder
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.HexFormat

/**
 * 서명하기 전의 Cloud Storage V4 서명 URL. 서명 방식(HMAC, RSA)과 관계없이 같은 형식이다.
 *
 * 형식: https://docs.cloud.google.com/storage/docs/authentication/signatures
 *
 * @property scope 자격 증명 범위. `날짜/위치/서비스/요청 형식`
 * @property stringToSign 서명할 문자열
 */
internal class UnsignedCloudStorageUrl private constructor(
    val scope: String,
    val stringToSign: String,
    private val unsignedUrl: String,
) {
    fun signedWith(signature: ByteArray): String = "$unsignedUrl&X-Goog-Signature=${hex(signature)}"

    companion object {
        private const val HOST = "storage.googleapis.com"

        // Cloud Storage는 위치에 아무 값이나 받는다. 버킷 위치가 바뀌어도 영향이 없게 고정한다.
        private const val LOCATION = "auto"
        private const val SERVICE = "storage"
        private const val REQUEST_TYPE = "goog4_request"
        private val TIMESTAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)

        /**
         * @param algorithm `X-Goog-Algorithm` 값
         * @param signer 서명하는 쪽. HMAC 키의 액세스 ID나 서비스 계정 이메일
         * @param headers 요청하는 쪽이 같은 값으로 보내야 하는 헤더. 서명에 넣는다
         * @param generation 객체의 세대 번호. 있으면 그 버전만 가리킨다
         */
        fun of(
            algorithm: String,
            signer: String,
            method: String,
            bucket: String,
            key: String,
            headers: Map<String, String>,
            at: Instant,
            validity: Duration,
            generation: String?,
        ): UnsignedCloudStorageUrl {
            val timestamp = TIMESTAMP.format(at)
            val scope = "${timestamp.substringBefore('T')}/$LOCATION/$SERVICE/$REQUEST_TYPE"
            val path = "/$bucket/" + key.split('/').joinToString("/", transform = ::encode)
            // 헤더 이름은 소문자로, 이름 순서대로 서명한다.
            val signed = (headers.mapKeys { it.key.lowercase() } + ("host" to HOST)).toSortedMap()
            val signedNames = signed.keys.joinToString(";")
            // 이름 순서대로 둔다. 서명할 때 매개변수가 정렬돼 있어야 한다.
            val query =
                listOfNotNull(
                    "X-Goog-Algorithm" to algorithm,
                    "X-Goog-Credential" to "$signer/$scope",
                    "X-Goog-Date" to timestamp,
                    "X-Goog-Expires" to validity.toSeconds().toString(),
                    "X-Goog-SignedHeaders" to signedNames,
                    generation?.let { "generation" to it },
                ).joinToString("&") { (name, value) -> "$name=${encode(value)}" }
            val headerLines = signed.map { (name, value) -> "$name:$value\n" }.joinToString("")
            val request = listOf(method, path, query, headerLines, signedNames, "UNSIGNED-PAYLOAD").joinToString("\n")
            return UnsignedCloudStorageUrl(
                scope = scope,
                stringToSign = listOf(algorithm, timestamp, scope, hex(sha256(request))).joinToString("\n"),
                unsignedUrl = "https://$HOST$path?$query",
            )
        }

        private fun sha256(text: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())

        private fun hex(bytes: ByteArray): String = HexFormat.of().formatHex(bytes)

        /** RFC 3986 퍼센트 인코딩. [URLEncoder]는 폼 형식이라 다르게 나오는 세 문자를 고친다. */
        private fun encode(value: String): String =
            URLEncoder
                .encode(value, Charsets.UTF_8)
                .replace("+", "%20")
                .replace("*", "%2A")
                .replace("%7E", "~")
    }
}
