package com.plasurf.adminapi.shared.time

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset

class DatabaseTimeTest {
    @Test
    @DisplayName("현재 시각은 반올림하지 않고 마이크로초로 자른다")
    fun truncatesToMicros() {
        val clock = Clock.fixed(Instant.parse("2026-12-25T00:00:00.123456999Z"), ZoneOffset.UTC)

        assertThat(clock.nowInMicros()).isEqualTo(Instant.parse("2026-12-25T00:00:00.123456Z"))
    }

    @Test
    @DisplayName("Clock의 시간대와 관계없이 UTC로 바꾼다")
    fun convertsToUtc() {
        val clock = Clock.fixed(Instant.parse("2026-12-25T00:00:00Z"), ZoneId.of("Asia/Seoul"))

        assertThat(clock.nowInMicros().toUtcOffset()).isEqualTo(OffsetDateTime.parse("2026-12-25T00:00:00Z"))
        assertThat(clock.nowInMicros().toUtcOffset().offset).isEqualTo(ZoneOffset.UTC)
    }
}
