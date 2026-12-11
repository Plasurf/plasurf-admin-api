package com.plasurf.adminapi.config

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import java.time.Clock
import java.time.ZoneOffset

@SpringBootTest
class ClockConfigTest {
    @Autowired
    private lateinit var clock: Clock

    // Clock 구현의 equals에 기대지 않고, 밖에서 볼 수 있는 동작(시간대, 현재 시각)만 확인한다.
    @Test
    @DisplayName("주입되는 Clock은 UTC 시간대이고 현재 시각을 반환한다")
    fun injectedClockIsUtcAndReturnsCurrentTime() {
        assertThat(clock.zone).isEqualTo(ZoneOffset.UTC)

        val before = Clock.systemUTC().instant()
        val now = clock.instant()
        val after = Clock.systemUTC().instant()
        assertThat(now).isBetween(before, after)
    }
}
