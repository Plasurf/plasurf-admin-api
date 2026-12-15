package com.plasurf.adminapi.config

import com.plasurf.adminapi.shared.adapter.inbound.web.ApiPaths
import org.springframework.context.annotation.Configuration
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.method.HandlerTypePredicate
import org.springframework.web.reactive.config.PathMatchConfigurer
import org.springframework.web.reactive.config.WebFluxConfigurer

/**
 * 모든 `@RestController`를 [API_BASE_PATH] 아래로 매핑한다.
 *
 * 로드밸런서는 `admin.plasurf.com/api/` 아래 경로를 그대로 넘기고(plasurf-docs infrastructure/deployment.md
 * "도메인과 진입"), 관리자 API 기본 주소는 `/api/v1`이다(design/api/README.md "기본 주소와 인증").
 * 전역 `spring.webflux.base-path`는 상태 확인 경로까지 옮겨서 쓰지 않았다. 컨트롤러에만 붙여 상태 확인은
 * `/actuator/health`에 남고 로드밸런서 경로 밖에 있다.
 */
@Configuration(proxyBeanMethods = false)
class WebConfig : WebFluxConfigurer {
    override fun configurePathMatching(configurer: PathMatchConfigurer) {
        configurer.addPathPrefix(API_BASE_PATH, HandlerTypePredicate.forAnnotation(RestController::class.java))
    }

    companion object {
        const val API_BASE_PATH = ApiPaths.BASE
    }
}
