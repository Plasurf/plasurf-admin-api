package com.plasurf.adminapi.auth.adapter.outbound.crypto

import com.plasurf.adminapi.auth.application.port.outbound.LoginThrottleKeyPort
import com.plasurf.adminapi.auth.domain.LoginThrottleKeys
import com.plasurf.adminapi.auth.domain.SourceAddress

/**
 * 로그인 실패 집계 키: 정규화 이메일과 접속 출처 문자열의 HMAC-SHA256.
 * 근거: plasurf-docs design/authentication.md "로그인 실패 제한"(다른 용도와 나눈 전용 키, 32바이트 이상)
 *
 * 키는 설정에서 받으므로 빈으로 자동 등록하지 않고 `config/LoginThrottleConfig`가 만든다. plasurf-api `LoginThrottleDigester`와 같은 방식이다.
 */
class HmacLoginThrottleKeyAdapter(
    key: String,
) : LoginThrottleKeyPort {
    private val digest = HmacDigest(key, "로그인 제한")

    override fun keysOf(
        email: String,
        source: SourceAddress,
    ) = LoginThrottleKeys(account = accountKeyOf(email), source = digest.of(source.value))

    override fun accountKeyOf(email: String): ByteArray = digest.of(email)
}
