package com.plasurf.adminapi.config

import com.plasurf.adminapi.place.adapter.outbound.geocoding.SgisRegionAdapter
import com.plasurf.adminapi.place.adapter.outbound.geocoding.UnavailableRegionAdapter
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.boot.convert.ApplicationConversionService
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.core.env.MapPropertySource
import java.time.Clock

// SGIS 인증 정보 설정.
class SgisConfigTest {
    private fun runner(
        key: String,
        secret: String,
        timeout: String = "3s",
    ) = ApplicationContextRunner {
        AnnotationConfigApplicationContext().apply { beanFactory.conversionService = ApplicationConversionService.getSharedInstance() }
    }.withUserConfiguration(SgisConfig::class.java)
        .withBean(Clock::class.java, { Clock.systemUTC() })
        // withPropertyValues는 값 끝의 줄바꿈을 잘라 내므로, 실제 환경 변수처럼 값을 그대로 넣는다.
        .withInitializer {
            it.environment.propertySources.addFirst(
                MapPropertySource(
                    "sgis",
                    mapOf("plasurf.sgis.consumer-key" to key, "plasurf.sgis.consumer-secret" to secret, "plasurf.sgis.timeout" to timeout),
                ),
            )
        }

    @Test
    @DisplayName("인증 정보가 둘 다 있으면 SGIS로 조회하고, 둘 다 없으면 앱은 뜨고 조회하지 않는다")
    fun choosesAdapter() {
        runner(KEY, SECRET).run { assertThat(it).hasSingleBean(SgisRegionAdapter::class.java) }
        runner("", "").run { assertThat(it).hasSingleBean(UnavailableRegionAdapter::class.java) }
    }

    @Test
    @DisplayName("하나만 있거나 공백·줄바꿈이 섞이거나 대기 시간이 0이거나 3초를 넘으면, 값을 드러내지 않고 시작을 막는다")
    fun rejectsInvalidSettings() {
        listOf(
            runner(KEY, ""),
            runner("", SECRET),
            runner("$KEY\n", SECRET),
            runner(KEY, "$SECRET "),
            runner(KEY, SECRET, timeout = "0s"),
            runner(KEY, SECRET, timeout = "3001ms"),
        ).forEachIndexed { index, runner ->
            runner.run { context ->
                assertThat(context).`as`("$index").hasFailed()
                assertThat(context.startupFailure!!.stackTraceToString()).doesNotContain(KEY, SECRET)
            }
        }
    }

    private companion object {
        const val KEY = "test-only-key"
        const val SECRET = "test-only-secret"
    }
}
