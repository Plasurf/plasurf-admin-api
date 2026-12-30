package com.plasurf.adminapi.auth.application.port.outbound

import com.plasurf.adminapi.auth.domain.LoginThrottleKeys
import com.plasurf.adminapi.auth.domain.LoginThrottleScope
import java.time.Instant

/**
 * 관리자(`ADMIN`) 로그인 실패 집계. 모든 메서드는 호출하는 유스케이스가 연 트랜잭션 안에서 부른다.
 * 근거: plasurf-docs design/authentication.md "로그인 실패 제한"
 */
interface LoginThrottlePort {
    /**
     * 같은 이메일이나 같은 출처의 시도를 트랜잭션이 끝날 때까지 한 줄로 세운다. 차단 확인 전에 부른다.
     * 잠그지 않으면 동시 요청이 모두 차단 확인을 통과해 비밀번호 검증 횟수가 제한되지 않는다.
     */
    suspend fun lock(keys: LoginThrottleKeys)

    /** 지금 차단 중이면 두 대상의 차단 종료 시각 중 늦은 값, 아니면 `null` */
    suspend fun latestBlockEnd(
        keys: LoginThrottleKeys,
        now: Instant,
    ): Instant?

    /**
     * 두 대상에 실패를 하나씩 더한다. 차단 중인 대상은 바꾸지 않는다.
     *
     * @return 이 실패로 새 차단이 시작된 대상
     */
    suspend fun recordFailure(
        keys: LoginThrottleKeys,
        now: Instant,
    ): Set<LoginThrottleScope>

    /** 로그인이나 비밀번호 재설정 성공. `ACCOUNT` 집계·차단·반복 차단 단계만 지우고 `SOURCE`는 유지한다. */
    suspend fun clearAccount(accountKey: ByteArray)
}
