package com.plasurf.adminapi.config

import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import tools.jackson.databind.cfg.CoercionAction
import tools.jackson.databind.cfg.CoercionInputShape
import tools.jackson.databind.type.LogicalType

/**
 * 요청 JSON 해석 규칙.
 *
 * Jackson은 기본으로 숫자·불리언을 문자열 필드에 넣어 준다(`"password": 123` → `"123"`). 계약은 타입이 틀린 입력을
 * `400 VALIDATION_FAILED`로 거절하므로(plasurf-docs design/api/README.md "오류와 재시도", docs/conventions.md "입력 검증")
 * 문자열 필드에는 JSON 문자열만 받는다. plasurf-api는 같은 규칙을 필드마다 `StringTokenOnly`로 걸었는데, 여기서는 빠뜨리는
 * 필드가 없도록 전역으로 건다.
 */
@Configuration(proxyBeanMethods = false)
class JacksonConfig {
    @Bean
    fun strictTextualInput(): JsonMapperBuilderCustomizer =
        JsonMapperBuilderCustomizer { builder ->
            builder.withCoercionConfig(LogicalType.Textual) { config ->
                listOf(CoercionInputShape.Integer, CoercionInputShape.Float, CoercionInputShape.Boolean)
                    .forEach { shape -> config.setCoercion(shape, CoercionAction.Fail) }
            }
        }
}
