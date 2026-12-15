package com.plasurf.adminapi.auth.domain

import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * 관리자 로그인 한 번. 브라우저에는 [AdminSessionToken] 원문을 쿠키로 주고, 저장소에는 해시만 둔다.
 *
 * 마지막 유효 요청부터 [IDLE_TIMEOUT], 로그인부터 [ABSOLUTE_TIMEOUT]이 지나면 끝난다.
 * 근거: plasurf-docs design/authentication.md "관리자 인증과 접근 복구", design/data-model.md `admin_sessions`
 */
data class AdminSession(
    val id: UUID,
    val adminId: UUID,
    val lastSeenAt: Instant,
    val idleExpiresAt: Instant,
    val expiresAt: Instant,
    val revokedAt: Instant?,
) {
    /** 폐기되지 않았고 두 만료 시각 전이면 쓸 수 있다. 만료 시각과 같은 순간부터는 쓸 수 없다. */
    fun isUsableAt(now: Instant): Boolean = revokedAt == null && now.isBefore(idleExpiresAt) && now.isBefore(expiresAt)

    /** 세션 검증을 통과한 요청 시각으로 유휴 만료를 늦춘다. 절대 만료는 바꾸지 않는다. */
    fun touchedAt(now: Instant): AdminSession = copy(lastSeenAt = now, idleExpiresAt = now.plus(IDLE_TIMEOUT))

    /** 응답의 `expiresAt`. 유휴 만료와 절대 만료 중 먼저 오는 시각이다 (plasurf-docs design/api/admin.md "관리자 세션 응답 형식"). */
    val effectiveExpiresAt: Instant get() = minOf(idleExpiresAt, expiresAt)

    companion object {
        val IDLE_TIMEOUT: Duration = Duration.ofMinutes(30)
        val ABSOLUTE_TIMEOUT: Duration = Duration.ofHours(8)

        /** [now]에 로그인한 새 세션. 유휴 만료는 30분 뒤, 절대 만료는 8시간 뒤다. */
        fun startedAt(
            id: UUID,
            adminId: UUID,
            now: Instant,
        ) = AdminSession(
            id = id,
            adminId = adminId,
            lastSeenAt = now,
            idleExpiresAt = now.plus(IDLE_TIMEOUT),
            expiresAt = now.plus(ABSOLUTE_TIMEOUT),
            revokedAt = null,
        )
    }
}
