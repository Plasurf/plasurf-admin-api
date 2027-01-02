package com.plasurf.adminapi.shared.persistence.micrometer

import com.plasurf.adminapi.shared.metrics.google.OtlpMessage
import com.plasurf.adminapi.support.PostgresTestDatabase
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.micrometer.registry.otlp.OtlpMeterRegistry
import io.r2dbc.pool.ConnectionPool
import io.r2dbc.pool.ConnectionPoolConfiguration
import io.r2dbc.spi.ConnectionFactories
import io.r2dbc.spi.R2dbcTimeoutException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import reactor.core.publisher.Mono
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

// 근거: plasurf-docs infrastructure/operations.md "앱에서 보내는 지표"(DB 연결 풀 사용 수·대기 시간)
class MeasuredConnectionFactoryTest {
    @Test
    @DisplayName("연결을 얻으면 걸린 시간을 재고, 풀이 차서 시간이 초과되면 초과 횟수만 세며 같은 오류를 올린다")
    fun measuresAcquisition() {
        val pool =
            ConnectionPool(
                ConnectionPoolConfiguration
                    .builder(ConnectionFactories.get(PostgresTestDatabase.unpooledR2dbcUrl()))
                    .initialSize(0)
                    .maxSize(1)
                    .maxAcquireTime(Duration.ofSeconds(3))
                    .build(),
            )
        val registry = SimpleMeterRegistry()
        val measured = MeasuredConnectionFactory(pool, "test", registry)

        try {
            val held = Mono.from(measured.create()).block()!!
            assertThatThrownBy { Mono.from(measured.create()).block() }.isInstanceOf(R2dbcTimeoutException::class.java)

            assertThat(
                registry
                    .get("r2dbc.pool.acquire")
                    .tag("name", "test")
                    .timer()
                    .count(),
            ).isEqualTo(1)
            assertThat(
                registry
                    .get("r2dbc.pool.timeout")
                    .tag("name", "test")
                    .counter()
                    .count(),
            ).isEqualTo(1.0)
            Mono.from(held.close()).block()
        } finally {
            pool.dispose()
        }
    }

    // Cloud Monitoring의 분포에는 구간 경계가 하나 이상 있어야 한다. https://docs.cloud.google.com/monitoring/api/ref_v3/rest/v3/TypedValue "Explicit"
    @Test
    @DisplayName("걸린 시간은 잰 값이 있든 없든 구간 경계와 함께 보낸다")
    fun exportsAcquisitionWithBounds() {
        listOf(0, 1).forEach { acquisitions ->
            val requests = CopyOnWriteArrayList<ByteArray>()
            val registry =
                OtlpMeterRegistry
                    .builder { key -> if (key == "otlp.step") "1d" else null }
                    .metricsSender { requests += it.metricsData }
                    .build()
            val measured =
                MeasuredConnectionFactory(ConnectionFactories.get(PostgresTestDatabase.unpooledR2dbcUrl()), "test", registry)
            repeat(acquisitions) { Mono.from(Mono.from(measured.create()).block()!!.close()).block() }
            registry.close()

            val histogram = OtlpMessage.parse(requests.single()).histograms.single()
            assertThat(histogram.bounds).containsExactly(1.0, 5.0, 10.0, 50.0, 100.0, 500.0, 1000.0, 5000.0)
            assertThat(histogram.counts).hasSize(histogram.bounds.size + 1)
            assertThat(histogram.counts.sum()).isEqualTo(acquisitions.toLong())
        }
    }
}
