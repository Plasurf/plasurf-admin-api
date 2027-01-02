package com.plasurf.adminapi.shared.persistence.micrometer

import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Timer
import io.r2dbc.spi.Connection
import io.r2dbc.spi.ConnectionFactory
import io.r2dbc.spi.R2dbcTimeoutException
import org.reactivestreams.Publisher
import reactor.core.publisher.Mono
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * 연결 풀에서 연결을 얻기까지 걸린 시간과, 기다리다 시간이 초과된 횟수를 센다. 사용 수와 대기 수는 Spring Boot가 풀에서 읽어 센다
 * (`r2dbc.pool.acquired`, `r2dbc.pool.pending`). R2DBC 풀은 시간을 알려 주지 않아 여기서 잰다.
 * 근거: plasurf-docs infrastructure/operations.md "앱에서 보내는 지표"
 *
 * @param pool 연결 풀
 * @param name 풀의 빈 이름. Spring Boot의 풀 지표와 같은 라벨(`name`)과 값이다
 */
class MeasuredConnectionFactory(
    private val pool: ConnectionFactory,
    name: String,
    registry: MeterRegistry,
) : ConnectionFactory by pool {
    // CONTRACT-GAP(#139): 지표 이름과 라벨이 정해져 있지 않아 Spring Boot의 R2DBC 풀 이름(r2dbc.pool.*)에 맞춘다.
    private val acquire =
        Timer
            .builder("r2dbc.pool.acquire")
            .tag("name", name)
            .serviceLevelObjectives(*BOUNDS)
            .register(registry)
    private val timeout = Counter.builder("r2dbc.pool.timeout").tag("name", name).register(registry)

    override fun create(): Publisher<out Connection> =
        Mono.defer {
            val started = System.nanoTime()
            Mono
                .from(pool.create())
                .doOnNext { acquire.record(System.nanoTime() - started, TimeUnit.NANOSECONDS) }
                .doOnError(R2dbcTimeoutException::class.java) { timeout.increment() }
        }

    private companion object {
        // 구간 경계가 없으면 Google이 값을 거절한다(경계가 하나 이상 있어야 한다). 마지막 경계는 연결을 기다리는 시한(max-acquire-time)이다.
        // 근거: https://docs.cloud.google.com/monitoring/api/ref_v3/rest/v3/TypedValue "Explicit"
        val BOUNDS = longArrayOf(1, 5, 10, 50, 100, 500, 1000, 5000).map(Duration::ofMillis).toTypedArray()
    }
}
