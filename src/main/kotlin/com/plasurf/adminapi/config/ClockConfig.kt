package com.plasurf.adminapi.config

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock

/**
 * The only source of the current time. Code takes this [Clock] by injection and never calls `Instant.now()` and the
 * like directly, so expiry rules (session idle 30 minutes, absolute 8 hours, link lifetimes) can be tested at their
 * boundaries with a fixed clock (REVIEW.md R-09, docs/conventions.md "시각"). `ArchitectureTest` enforces this.
 */
@Configuration(proxyBeanMethods = false)
class ClockConfig {
    @Bean
    fun clock(): Clock = Clock.systemUTC()
}
