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

    @Test
    @DisplayName("주입되는 Clock은 UTC 시스템 시계다")
    fun injectedClockIsSystemUtc() {
        assertThat(clock.zone).isEqualTo(ZoneOffset.UTC)
        assertThat(clock).isEqualTo(Clock.systemUTC())
    }
}
