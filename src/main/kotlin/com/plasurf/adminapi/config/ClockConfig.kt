package com.plasurf.adminapi.config

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock

/**
 * 현재 시각의 유일한 출처. 코드는 이 [Clock]을 주입받고 `Instant.now()` 같은 직접 호출을 하지 않는다.
 * 세션 유휴 30분·절대 8시간, 링크 유효기간 같은 만료 규칙을 고정 시각으로 경계값까지 테스트하기 위해서다
 * (REVIEW.md R-09, docs/conventions.md "시각"). `ArchitectureTest`가 검사한다.
 */
@Configuration(proxyBeanMethods = false)
class ClockConfig {
    @Bean
    fun clock(): Clock = Clock.systemUTC()
}
