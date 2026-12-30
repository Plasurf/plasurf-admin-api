package com.plasurf.adminapi.config

import com.plasurf.adminapi.shared.google.metadata.MetadataAccessToken
import com.plasurf.adminapi.shared.metrics.google.GoogleMetricsSender
import io.micrometer.registry.otlp.OtlpMetricsSender
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.micrometer.metrics.autoconfigure.export.ConditionalOnEnabledMetricsExport
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.net.http.HttpClient
import java.time.Duration

/**
 * 지표 전송. Spring Boot의 OTLP 자동 설정을 쓰고 전송기만 바꾼다. 보낼 지표, 간격, 리소스 속성은 `application.yaml`의 `management`에 있다.
 * 근거: plasurf-docs infrastructure/operations.md "앱에서 보내는 지표"
 */
@Configuration(proxyBeanMethods = false)
class MetricsConfig {
    /** 조건은 Spring Boot가 OTLP 전송을 켜는 조건과 같다. 다르면 토큰 없이 보내는 기본 전송기가 쓰일 수 있다. */
    @Bean
    @ConditionalOnEnabledMetricsExport("otlp")
    fun otlpMetricsSender(
        @Value("\${plasurf.metrics.project-id:}") projectId: String,
        @Value("\${plasurf.metrics.location:}") location: String,
    ): OtlpMetricsSender {
        require(projectId.isNotBlank() && location.isNotBlank()) {
            "지표를 켜면 ADMIN_METRICS_PROJECT_ID와 ADMIN_METRICS_LOCATION이 필요하다"
        }
        val http =
            HttpClient
                .newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(2))
                .build()
        return GoogleMetricsSender(http, MetadataAccessToken(http))
    }
}
