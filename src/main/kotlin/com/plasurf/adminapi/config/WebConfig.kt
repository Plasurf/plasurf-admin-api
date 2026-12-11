package com.plasurf.adminapi.config

import org.springframework.context.annotation.Configuration
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.method.HandlerTypePredicate
import org.springframework.web.reactive.config.PathMatchConfigurer
import org.springframework.web.reactive.config.WebFluxConfigurer

/**
 * Serves every `@RestController` under [API_BASE_PATH].
 *
 * The load balancer forwards paths under `admin.plasurf.com/api/` unchanged (plasurf-docs infrastructure/deployment.md
 * "도메인과 진입"), and the admin API base address is `/api/v1` (design/api/README.md "기본 주소와 인증").
 * Only controllers get the prefix, so health checks stay under `/actuator/health`, outside the load balancer path.
 */
@Configuration(proxyBeanMethods = false)
class WebConfig : WebFluxConfigurer {
    override fun configurePathMatching(configurer: PathMatchConfigurer) {
        configurer.addPathPrefix(API_BASE_PATH, HandlerTypePredicate.forAnnotation(RestController::class.java))
    }

    companion object {
        const val API_BASE_PATH = "/api/v1"
    }
}
