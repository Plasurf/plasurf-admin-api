package com.plasurf.adminapi.auth.adapter.outbound.crypto

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 집계 키를 만드는 HMAC-SHA256. 이메일과 IP 원문 대신 이 값을 저장한다. 용도마다 다른 키로 만든다.
 *
 * @param key 32바이트 이상인 비밀값
 * @param purpose 키가 짧을 때 어느 설정인지 알리는 이름. 키 값은 메시지에 넣지 않는다
 */
internal class HmacDigest(
    key: String,
    purpose: String,
) {
    private val secret: SecretKeySpec

    init {
        val bytes = key.toByteArray(Charsets.UTF_8)
        // 공백만으로 된 값은 길이를 채워도 비밀이 없는 키라 거부한다.
        require(bytes.size >= MIN_KEY_BYTES && key.isNotBlank()) {
            "$purpose HMAC 키는 공백이 아닌 ${MIN_KEY_BYTES}바이트 이상이어야 한다"
        }
        secret = SecretKeySpec(bytes, ALGORITHM)
    }

    // Mac은 스레드 안전하지 않아 매번 만든다.
    fun of(value: String): ByteArray =
        Mac.getInstance(ALGORITHM).run {
            init(secret)
            doFinal(value.toByteArray(Charsets.UTF_8))
        }

    private companion object {
        const val ALGORITHM = "HmacSHA256"
        const val MIN_KEY_BYTES = 32
    }
}
