package com.plasurf.adminapi.config

import com.plasurf.adminapi.support.PostgresTestDatabase
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.jetbrains.exposed.v1.r2dbc.transactions.suspendTransaction
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.time.Duration

// 값은 이 저장소가 정한다: docs/architecture.md "데이터베이스"
@SpringBootTest
class DatabaseTimeoutConfigTest {
    @Autowired
    private lateinit var database: R2dbcDatabase

    @Test
    @DisplayName("앱의 연결은 기본으로 잠금 3초, 문장 10초, 멈춘 트랜잭션 30초 제한을 쓴다")
    fun appliesDefaults() {
        val applied =
            listOf("lock_timeout", "statement_timeout", "idle_in_transaction_session_timeout").map { name ->
                runBlocking {
                    suspendTransaction(db = database) {
                        exec("SELECT current_setting('$name')") { it.get(0, String::class.java) }!!.single()
                    }
                }
            }

        assertThat(applied).containsExactly("3s", "10s", "30s")
    }

    @Test
    @DisplayName("제한이 꺼지는 0과 단위를 빠뜨려 밀리초가 된 값은 거절하고, 어느 설정인지 알린다")
    fun rejectsTooShort() {
        listOf(Duration.ZERO, Duration.ofMillis(3), Duration.ofMillis(99)).forEach { short ->
            assertThatThrownBy { properties(lock = short) }.hasMessageContaining("plasurf.database.lock-timeout")
            assertThatThrownBy { properties(statement = short) }.hasMessageContaining("plasurf.database.statement-timeout")
            assertThatThrownBy { properties(idle = short) }.hasMessageContaining("plasurf.database.idle-in-transaction-timeout")
        }
        assertThatThrownBy { properties(statement = Duration.ofMillis(1_500)) }.hasMessageContaining("1초 단위")
        assertThat(properties(lock = Duration.ofMillis(100)).lockTimeout).isEqualTo(Duration.ofMillis(100))
    }

    @Test
    @DisplayName("PostgreSQL의 상한까지 받고, 넘는 값은 어느 설정인지 알리며 거절한다")
    fun rejectsTooLong() {
        val max = Duration.ofMillis(Int.MAX_VALUE.toLong())
        val long = Duration.ofDays(30)

        assertThat(properties(lock = max, idle = max).toSessionOptions()).containsEntry("lock_timeout", "2147483647")
        assertThatThrownBy { properties(lock = max.plusMillis(1)) }.hasMessageContaining("plasurf.database.lock-timeout")
        assertThatThrownBy { properties(statement = long) }.hasMessageContaining("plasurf.database.statement-timeout")
        assertThatThrownBy { properties(idle = long) }.hasMessageContaining("plasurf.database.idle-in-transaction-timeout")
    }

    private fun properties(
        lock: Duration = Duration.ofSeconds(3),
        statement: Duration = Duration.ofSeconds(10),
        idle: Duration = Duration.ofSeconds(30),
    ) = DatabaseTimeoutProperties(lock, statement, idle)

    private companion object {
        @JvmStatic
        @DynamicPropertySource
        fun database(registry: DynamicPropertyRegistry) = PostgresTestDatabase.registerR2dbc(registry)
    }
}
