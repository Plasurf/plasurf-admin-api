package com.plasurf.adminapi.config

import io.r2dbc.spi.Option
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.r2dbc.autoconfigure.ConnectionFactoryOptionsBuilderCustomizer
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Duration

/**
 * 모든 DB 연결에 PostgreSQL의 시간 제한을 건다. 제한이 없으면 풀리지 않는 잠금을 기다리는 요청이 연결 풀을 채워, 관계없는 요청까지
 * 연결을 얻지 못한다. 연결할 때 한 번 보내므로 트랜잭션마다 설정하는 문장이 늘지 않는다.
 *
 * 값은 계약이 정하지 않아 이 앱이 정한다 (docs/architecture.md "데이터베이스").
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(DatabaseTimeoutProperties::class)
class DatabaseTimeoutConfig {
    @Bean
    fun databaseTimeouts(properties: DatabaseTimeoutProperties) =
        ConnectionFactoryOptionsBuilderCustomizer { it.option(SESSION_OPTIONS, properties.toSessionOptions()) }

    private companion object {
        /** r2dbc-postgresql이 연결할 때 보내는 서버 설정. 드라이버는 실행할 때만 필요한 의존성이라 상수 대신 이름으로 지정한다. */
        val SESSION_OPTIONS: Option<Map<String, String>> = Option.valueOf("options")
    }
}

/**
 * `plasurf.database.*`. PostgreSQL은 0을 제한 없음으로 읽고, 단위를 빠뜨린 `3`은 3밀리초가 된다. 둘 다 시작할 때 막는다.
 * 상한을 넘는 값은 DB가 연결을 거절해 모든 요청이 실패하므로 함께 막는다.
 *
 * @property lockTimeout 잠금 하나를 기다리는 시간. 행 잠금과 advisory lock에 모두 걸린다
 * @property statementTimeout 문장 하나를 실행하는 시간. 잠금을 기다린 시간도 들어간다. Exposed가 초 단위로만 받아 1초 단위로 정한다
 * @property idleInTransactionTimeout 트랜잭션을 연 채 다음 문장을 보내지 않는 시간. 넘으면 DB가 연결을 끊고 롤백한다
 */
@ConfigurationProperties("plasurf.database")
data class DatabaseTimeoutProperties(
    val lockTimeout: Duration,
    val statementTimeout: Duration,
    val idleInTransactionTimeout: Duration,
) {
    init {
        mapOf(
            "lock-timeout" to lockTimeout,
            "statement-timeout" to statementTimeout,
            "idle-in-transaction-timeout" to idleInTransactionTimeout,
        ).forEach { (name, value) ->
            require(value >= MIN) { "plasurf.database.$name 은 ${MIN.toMillis()}ms 이상이어야 한다(예: 3s)" }
            require(value <= MAX) { "plasurf.database.$name 은 PostgreSQL의 상한(${MAX.toMillis()}ms, 약 24일)을 넘을 수 없다" }
        }
        require(statementTimeout == Duration.ofSeconds(statementTimeout.toSeconds())) {
            "plasurf.database.statement-timeout 은 1초 단위여야 한다(예: 10s)"
        }
    }

    /** PostgreSQL은 단위가 없는 값을 밀리초로 읽는다. */
    fun toSessionOptions(): Map<String, String> =
        mapOf(
            "lock_timeout" to lockTimeout.toMillis().toString(),
            "statement_timeout" to statementTimeout.toMillis().toString(),
            "idle_in_transaction_session_timeout" to idleInTransactionTimeout.toMillis().toString(),
        )

    private companion object {
        val MIN: Duration = Duration.ofMillis(100)

        /** 세 설정의 `pg_settings.max_val`. */
        val MAX: Duration = Duration.ofMillis(Int.MAX_VALUE.toLong())
    }
}
