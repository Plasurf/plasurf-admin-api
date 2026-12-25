package com.plasurf.adminapi.auth.application.port.outbound

import com.plasurf.adminapi.auth.domain.LoginThrottleKeys
import com.plasurf.adminapi.auth.domain.SourceAddress

/** 집계 키. 원문 이메일과 IP 대신 로그인 제한 전용 키의 HMAC을 쓴다 (plasurf-docs design/data-model.md `login_throttles`). */
interface LoginThrottleKeyPort {
    /** @param email 정규화한 이메일 */
    fun keysOf(
        email: String,
        source: SourceAddress,
    ): LoginThrottleKeys

    /** 접속 출처 없이 `ACCOUNT` 집계만 다룰 때 쓰는 키. [keysOf]의 `account`와 같은 값이다. */
    fun accountKeyOf(email: String): ByteArray
}
