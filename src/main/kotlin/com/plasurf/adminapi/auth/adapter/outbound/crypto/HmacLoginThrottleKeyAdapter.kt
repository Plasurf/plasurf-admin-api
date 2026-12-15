package com.plasurf.adminapi.auth.adapter.outbound.crypto

import com.plasurf.adminapi.auth.application.port.outbound.LoginThrottleKeyPort
import com.plasurf.adminapi.auth.domain.LoginThrottleKeys
import com.plasurf.adminapi.auth.domain.SourceAddress
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 로그인 실패 집계 키: 정규화 이메일과 접속 출처 문자열의 HMAC-SHA256.
 * 근거: plasurf-docs design/authentication.md "로그인 실패 제한"(다른 용도와 나눈 전용 키, 32바이트 이상)
 *
 * 키는 설정에서 받으므로 빈으로 자동 등록하지 않고 `config/LoginThrottleConfig`가 만든다. plasurf-api `LoginThrottleDigester`와 같은 방식이다.
 */
class HmacLoginThrottleKeyAdapter(
    key: String,
) : LoginThrottleKeyPort {
    private val secret: SecretKeySpec

    init {
        val bytes = key.toByteArray(Charsets.UTF_8)
        // 공백만으로 된 값은 길이를 채워도 비밀이 없는 키라 거부한다.
        require(bytes.size >= MIN_KEY_BYTES && key.isNotBlank()) {
            "로그인 제한 HMAC 키는 공백이 아닌 ${MIN_KEY_BYTES}바이트 이상이어야 한다"
        }
        secret = SecretKeySpec(bytes, ALGORITHM)
    }

    override fun keysOf(
        email: String,
        source: SourceAddress,
    ) = LoginThrottleKeys(account = digest(email), source = digest(source.value))

    // Mac은 스레드 안전하지 않아 매번 만든다.
    private fun digest(value: String): ByteArray =
        Mac.getInstance(ALGORITHM).run {
            init(secret)
            doFinal(value.toByteArray(Charsets.UTF_8))
        }

    private companion object {
        const val ALGORITHM = "HmacSHA256"
        const val MIN_KEY_BYTES = 32
    }
}
