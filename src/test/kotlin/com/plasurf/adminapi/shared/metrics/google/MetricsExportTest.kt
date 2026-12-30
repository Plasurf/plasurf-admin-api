package com.plasurf.adminapi.shared.metrics.google

import com.plasurf.adminapi.AdminApiApplication
import com.plasurf.adminapi.support.PostgresTestDatabase
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.registry.otlp.OtlpConfig
import io.micrometer.registry.otlp.OtlpMeterRegistry
import io.micrometer.registry.otlp.OtlpMetricsSender
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.jetbrains.exposed.v1.r2dbc.transactions.suspendTransaction
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Primary
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 앱을 띄우고 닫아 실제로 보내는 지표를 확인한다. 끝날 때의 전송을 보려고 테스트 프레임워크의 컨텍스트를 쓰지 않는다.
 * 근거: plasurf-docs infrastructure/operations.md "앱에서 보내는 지표"
 */
class MetricsExportTest {
    @Test
    @DisplayName("켜면 끝날 때 마지막 값을 보내고, 정한 지표와 라벨, 리소스 속성만 담는다")
    fun sendsOnlyDefinedMetrics() {
        // 60초로 두면 분 경계에서 시작한 정기 전송이 종료 전송과 섞일 수 있다.
        val context = start(*ENABLED, "management.otlp.metrics.export.step=1d", receiver = true)
        val received = context.getBean(Receiver::class.java).requests
        context.use {
            runBlocking { suspendTransaction(db = it.getBean(R2dbcDatabase::class.java)) { exec("SELECT 1") } }
            assertThat(it.getBean(OtlpConfig::class.java).batchSize()).isEqualTo(100)
            assertThat(
                it
                    .getBean(MeterRegistry::class.java)
                    .get("r2dbc.pool.acquire")
                    .timer()
                    .count(),
            ).isPositive()
            assertThat(received).isEmpty()
        }

        val message = OtlpMessage.parse(received.single())
        assertThat(message.points).containsExactlyInAnyOrderElementsOf(POINTS)
        assertThat(message.resource).containsAllEntriesOf(
            mapOf(
                "gcp.project_id" to "test-project",
                "cloud.region" to "test-region",
                "cloud.platform" to "gcp_cloud_run",
                "service.name" to "admin-api",
            ),
        )
        assertThat(message.resource.keys.filterNot { it.startsWith("telemetry.sdk.") })
            .containsExactlyInAnyOrder("gcp.project_id", "cloud.region", "cloud.platform", "service.name", "service.instance.id")
        assertThat(UUID.fromString(message.resource["service.instance.id"])).isNotNull()
    }

    @Test
    @DisplayName("설정이 없으면 보내는 빈이 없고, 정한 지표만 센다. 기본 간격은 60초이고 주소는 전송기가 토큰을 보내는 주소다")
    fun sendsNothingByDefault() {
        start().use { context ->
            assertThat(context.getBeanNamesForType(OtlpMeterRegistry::class.java)).isEmpty()
            assertThat(context.getBeanNamesForType(OtlpMetricsSender::class.java)).isEmpty()
            assertThat(
                context
                    .getBean(MeterRegistry::class.java)
                    .meters
                    .map { it.id.name }
                    .toSet(),
            ).isEqualTo(POINTS.map { it.substringBefore('{').removeSuffix(".max") }.toSet())
            assertThat(context.environment.getProperty("management.otlp.metrics.export.step", Duration::class.java)).hasSeconds(60)
            assertThat(context.environment.getProperty("management.otlp.metrics.export.url")).isEqualTo(GoogleMetricsSender.ENDPOINT)
        }
    }

    @Test
    @DisplayName("켰으면 Google 전송기를 쓰고, 프로젝트나 리전이 없으면 시작하지 않는다")
    fun needsProjectAndLocation() {
        start(*ENABLED, "management.otlp.metrics.export.step=1d", "management.otlp.metrics.export.url=http://localhost:1/").use {
            assertThat(it.getBean(OtlpMetricsSender::class.java)).isInstanceOf(GoogleMetricsSender::class.java)
        }
        listOf("ADMIN_METRICS_PROJECT_ID", "ADMIN_METRICS_LOCATION").forEach { name ->
            // 같은 설정을 두 번 넘기면 Spring이 값을 쉼표로 이어 붙이므로 원래 값을 빼고 넘긴다.
            val settings = ENABLED.filterNot { it.startsWith("$name=") } + "$name="
            assertThatThrownBy { start(*settings.toTypedArray()).close() }.`as`(name).rootCause().hasMessageContaining(name)
        }
    }

    @Test
    @DisplayName("켜고 끄는 값이 비었거나 불리언이 아니면 시작하지 않는다")
    fun rejectsNonBooleanSwitch() {
        listOf("", "enabled").forEach { value ->
            val settings = ENABLED.filterNot { it.startsWith("ADMIN_METRICS_ENABLED=") } + "ADMIN_METRICS_ENABLED=$value"
            assertThatThrownBy { start(*settings.toTypedArray()).close() }.`as`("'$value'").isInstanceOf(Exception::class.java)
        }
    }

    private fun start(
        vararg settings: String,
        receiver: Boolean = false,
    ): ConfigurableApplicationContext {
        val sources = listOfNotNull(AdminApiApplication::class.java, Receiver::class.java.takeIf { receiver })
        val arguments = PostgresTestDatabase.appProperties.map { (name, value) -> "$name=$value" } + "server.port=0" + settings
        return SpringApplicationBuilder(*sources.toTypedArray()).run(*arguments.map { "--$it" }.toTypedArray())
    }

    @Configuration(proxyBeanMethods = false)
    class Receiver {
        val requests = CopyOnWriteArrayList<ByteArray>()

        @Bean
        @Primary
        fun receivingSender() = OtlpMetricsSender { requests += it.metricsData }
    }

    private companion object {
        val ENABLED = arrayOf("ADMIN_METRICS_ENABLED=true", "ADMIN_METRICS_PROJECT_ID=test-project", "ADMIN_METRICS_LOCATION=test-region")
        val POOL =
            listOf("r2dbc.pool.acquired", "r2dbc.pool.pending", "r2dbc.pool.acquire", "r2dbc.pool.acquire.max", "r2dbc.pool.timeout")
                .map { "$it{name=connectionFactory}" }
        val MAIL =
            listOf("INVITATION", "PASSWORD_RESET").flatMap { purpose ->
                listOf("ACCEPTED", "FAILED", "UNCONFIRMED").map { "plasurf.mail.sends{purpose=$purpose, realm=ADMIN, result=$it}" } +
                    "plasurf.mail.rate_limited{purpose=$purpose, realm=ADMIN}" +
                    listOf("REQUEST_RATE", "DAILY_QUOTA", "MONTHLY_QUOTA")
                        .map { "plasurf.mail.provider_limit_exceeded{limit_type=$it, purpose=$purpose, realm=ADMIN}" }
            }
        val LOGIN = listOf("ACCOUNT", "SOURCE").map { "plasurf.login.blocks{realm=ADMIN, scope=$it}" }
        val POINTS = POOL + MAIL + LOGIN
    }
}
