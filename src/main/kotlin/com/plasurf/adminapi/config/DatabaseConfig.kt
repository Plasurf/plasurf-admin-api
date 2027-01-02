package com.plasurf.adminapi.config

import com.plasurf.adminapi.shared.persistence.micrometer.MeasuredConnectionFactory
import io.micrometer.core.instrument.MeterRegistry
import io.r2dbc.spi.ConnectionFactory
import io.r2dbc.spi.ConnectionFactoryOptions
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabaseConfig
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
class DatabaseConfig {
    @Bean
    fun exposedDatabase(
        connectionFactory: ConnectionFactory,
        registry: MeterRegistry,
        timeouts: DatabaseTimeoutProperties,
    ): R2dbcDatabase =
        R2dbcDatabase.connect(
            connectionFactory = MeasuredConnectionFactory(connectionFactory, name = "connectionFactory", registry),
            databaseConfig =
                R2dbcDatabaseConfig {
                    defaultMaxAttempts = 1
                    // Exposed는 문장마다 이 값(기본 0, 제한 없음)으로 statement_timeout을 다시 정한다. 연결에 건 제한이 지워지지 않게 맞춘다.
                    defaultQueryTimeout = timeouts.statementTimeout.toSeconds().toInt()
                    // 연결 풀로 감싼 ConnectionFactory에서는 Exposed가 드라이버를 알아낼 수 없어 직접 지정한다.
                    connectionFactoryOptions { option(ConnectionFactoryOptions.DRIVER, "postgresql") }
                },
        )
}
