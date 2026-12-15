package com.plasurf.adminapi.auth.application.port.outbound

import com.plasurf.adminapi.auth.domain.AdminSession
import java.time.Instant
import java.util.UUID

interface AdminSessionPort {
    suspend fun create(
        session: AdminSession,
        tokenHash: ByteArray,
    )

    suspend fun loadByTokenHash(tokenHash: ByteArray): AdminSession?

    /**
     * [session]의 `lastSeenAt`·`idleExpiresAt`을 저장한다. 그사이 다른 요청이 폐기했거나 [now] 기준으로 만료된 세션은
     * 바꾸지 않고 `false`를 돌려준다.
     */
    suspend fun touch(
        session: AdminSession,
        now: Instant,
    ): Boolean

    /** 아직 폐기되지 않은 세션이면 [now]로 폐기한다. */
    suspend fun revoke(
        sessionId: UUID,
        now: Instant,
    )
}
