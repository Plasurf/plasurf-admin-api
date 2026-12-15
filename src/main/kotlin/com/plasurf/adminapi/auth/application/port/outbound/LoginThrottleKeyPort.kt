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
}
