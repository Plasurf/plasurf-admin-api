package com.plasurf.adminapi.auth.application.port.outbound

import com.plasurf.adminapi.auth.domain.PasswordResetRequestKeys
import com.plasurf.adminapi.auth.domain.PasswordResetRequestScope
import com.plasurf.adminapi.auth.domain.SourceAddress
import java.time.Instant

/** 집계 키. 로그인 실패 집계와 나눈 전용 키의 HMAC이다 (plasurf-docs design/data-model.md `password_reset_requests`). */
interface PasswordResetRequestKeyPort {
    /** @param email 정규화한 이메일 */
    fun keysOf(
        email: String,
        source: SourceAddress,
    ): PasswordResetRequestKeys
}

/** 관리자(`ADMIN`) 재설정 요청 집계. 모두 호출하는 유스케이스가 연 트랜잭션 안에서 부른다. */
interface PasswordResetRequestLogPort {
    /** 같은 범위의 검사와 기록을 트랜잭션이 끝날 때까지 한 줄로 세운다. */
    suspend fun lock(
        scope: PasswordResetRequestScope,
        key: ByteArray,
    )

    /** [now] 기준으로 아직 집계 구간 안인 요청 시각. */
    suspend fun countedAt(
        scope: PasswordResetRequestScope,
        key: ByteArray,
        now: Instant,
    ): List<Instant>

    suspend fun record(
        scope: PasswordResetRequestScope,
        key: ByteArray,
        now: Instant,
    )
}
