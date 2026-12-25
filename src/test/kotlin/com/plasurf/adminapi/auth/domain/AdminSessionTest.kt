package com.plasurf.adminapi.auth.domain

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.HexFormat
import java.util.UUID

// plasurf-docs design/authentication.md "관리자 인증과 접근 복구", design/api/admin.md "관리자 세션 응답 형식"
class AdminSessionTest {
    private val loginAt = Instant.parse("2026-12-15T00:00:00Z")
    private val session =
        AdminSession(
            id = UUID.randomUUID(),
            adminId = UUID.randomUUID(),
            lastSeenAt = loginAt,
            idleExpiresAt = loginAt.plus(Duration.ofMinutes(30)),
            expiresAt = loginAt.plus(Duration.ofHours(8)),
            revokedAt = null,
        )

    @Test
    @DisplayName("유휴 만료 직전까지 쓸 수 있고 유휴 만료 시각부터는 쓸 수 없다")
    fun idleExpiryBoundary() {
        assertThat(session.isUsableAt(session.idleExpiresAt.minusNanos(1_000))).isTrue()
        assertThat(session.isUsableAt(session.idleExpiresAt)).isFalse()
    }

    @Test
    @DisplayName("유휴 만료가 남아 있어도 절대 만료 시각부터는 쓸 수 없다")
    fun absoluteExpiryBoundary() {
        val lateTouch = session.copy(idleExpiresAt = session.expiresAt.plus(Duration.ofMinutes(10)))

        assertThat(lateTouch.isUsableAt(session.expiresAt.minusNanos(1_000))).isTrue()
        assertThat(lateTouch.isUsableAt(session.expiresAt)).isFalse()
    }

    @Test
    @DisplayName("폐기한 세션은 만료 전이어도 쓸 수 없다")
    fun revokedSessionIsUnusable() {
        assertThat(session.copy(revokedAt = loginAt).isUsableAt(loginAt.plusSeconds(1))).isFalse()
    }

    @Test
    @DisplayName("요청 시각으로 갱신하면 유휴 만료는 그 시각부터 30분 뒤가 되고 절대 만료는 그대로다")
    fun touchExtendsOnlyIdleExpiry() {
        val now = loginAt.plus(Duration.ofMinutes(20))

        val touched = session.touchedAt(now)

        assertThat(touched.lastSeenAt).isEqualTo(now)
        assertThat(touched.idleExpiresAt).isEqualTo(now.plus(Duration.ofMinutes(30)))
        assertThat(touched.expiresAt).isEqualTo(session.expiresAt)
    }

    @Test
    @DisplayName("응답의 만료 시각은 유휴 만료와 절대 만료 중 먼저 오는 시각이다")
    fun effectiveExpiryIsTheEarlierOne() {
        assertThat(session.effectiveExpiresAt).isEqualTo(session.idleExpiresAt)

        val nearAbsolute = session.touchedAt(session.expiresAt.minus(Duration.ofMinutes(5)))
        assertThat(nearAbsolute.effectiveExpiresAt).isEqualTo(session.expiresAt)
    }

    @Test
    @DisplayName("세션 토큰은 base64url 43자만 받고 같은 값은 같은 SHA-256 해시가 된다")
    fun tokenFormatAndHash() {
        val token = "A".repeat(42) + "_"

        assertThat(AdminSessionToken.isWellFormed(token)).isTrue()
        assertThat(AdminSessionToken.isWellFormed("A".repeat(42))).isFalse()
        assertThat(AdminSessionToken.isWellFormed("A".repeat(42) + "=")).isFalse()
        assertThat(AdminSessionToken.isWellFormed("A".repeat(42) + "+")).isFalse()
        assertThat(AdminSessionToken.hashOf(token)).hasSize(32).isEqualTo(AdminSessionToken.hashOf(token))
    }

    @Test
    @DisplayName("새 세션은 로그인 시각부터 유휴 30분, 절대 8시간 뒤에 만료된다")
    fun startedSessionExpiries() {
        val started = AdminSession.startedAt(UUID.randomUUID(), UUID.randomUUID(), loginAt)

        assertThat(started.lastSeenAt).isEqualTo(loginAt)
        assertThat(started.idleExpiresAt).isEqualTo(loginAt.plus(Duration.ofMinutes(30)))
        assertThat(started.expiresAt).isEqualTo(loginAt.plus(Duration.ofHours(8)))
        assertThat(started.revokedAt).isNull()
    }

    @Test
    @DisplayName("새로 만든 세션 토큰은 형식 검사를 통과하고 매번 다르며, 저장용 해시는 원문의 SHA-256이다")
    fun generatedTokens() {
        val first = AdminSessionToken.generate()
        val second = AdminSessionToken.generate()

        assertThat(AdminSessionToken.isWellFormed(first.value)).isTrue()
        assertThat(first.value).isNotEqualTo(second.value)
        assertThat(first.hash).isEqualTo(AdminSessionToken.hashOf(first.value))
        assertThat(first.toString()).doesNotContain(first.value)
    }

    @Test
    @DisplayName("이미 발급한 세션 토큰의 해시는 바뀌지 않는다")
    fun keepsStoredHashFormat() {
        // 값은 `printf '<토큰>' | shasum -a 256`으로 따로 계산했다. 바뀌면 이미 저장된 로그인 세션을 찾지 못한다.
        val token = "plasurf-fixed-token-for-hash-compat-0123456"

        assertThat(AdminSessionToken.isWellFormed(token)).isTrue()
        assertThat(HexFormat.of().formatHex(AdminSessionToken.hashOf(token)))
            .isEqualTo("321e643527b7e14ce55c96a2aaf16f61249de6937cd30fbe45058a1154f00041")
    }
}
