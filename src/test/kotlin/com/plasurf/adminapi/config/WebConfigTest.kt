package com.plasurf.adminapi.config

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.reactive.result.method.annotation.RequestMappingHandlerMapping

// Contract: plasurf-docs design/api/README.md "기본 주소와 인증" (https://admin.plasurf.com/api/v1)
@SpringBootTest
@Import(WebConfigTest.ProbeControllerConfig::class)
class WebConfigTest {
    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private lateinit var mapping: RequestMappingHandlerMapping

    @Test
    @DisplayName("RestController의 경로는 컨트롤러에 적지 않아도 /api/v1 아래로 매핑된다")
    fun restControllersAreServedUnderApiV1() {
        val patterns =
            mapping.handlerMethods
                .filterValues { it.beanType == ProbeController::class.java }
                .keys
                .flatMap { info -> info.patternsCondition.patterns.map { it.patternString } }

        assertThat(patterns).containsExactly("/api/v1/probe")
    }

    @TestConfiguration(proxyBeanMethods = false)
    class ProbeControllerConfig {
        @Bean
        fun probeController() = ProbeController()
    }

    @RestController
    class ProbeController {
        @GetMapping("/probe")
        fun probe() = "ok"
    }
}
