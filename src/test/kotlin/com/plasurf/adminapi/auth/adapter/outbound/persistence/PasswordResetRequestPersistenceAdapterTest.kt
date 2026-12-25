package com.plasurf.adminapi.auth.adapter.outbound.persistence

import com.plasurf.adminapi.auth.domain.PasswordResetRequestScope
import com.plasurf.adminapi.support.PostgresTestDatabase
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.jetbrains.exposed.v1.r2dbc.transactions.suspendTransaction
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.security.SecureRandom
import java.time.Duration
import java.time.Instant

// plasurf-docs design/data-model.md password_reset_requests
@SpringBootTest
class PasswordResetRequestPersistenceAdapterTest {
    @Autowired
    private lateinit var database: R2dbcDatabase

    private val adapter = PasswordResetRequestPersistenceAdapter()
    private val key = ByteArray(32).also(SecureRandom()::nextBytes)
    private val t0 = Instant.parse("2026-12-25T00:00:00Z")

    private fun <T> tx(block: suspend () -> T): T = runBlocking { suspendTransaction(db = database) { block() } }

    @Test
    @DisplayName("요청은 정확히 60분이 되는 순간 집계에서 빠지고, 다른 범위의 같은 키는 세지 않는다")
    fun countsOnlyWindowAndScope() {
        tx { adapter.record(PasswordResetRequestScope.SOURCE, key, t0) }
        val hour = Duration.ofMinutes(60)

        assertThat(tx { adapter.countedAt(PasswordResetRequestScope.SOURCE, key, t0.plus(hour).minusNanos(1_000)) }).containsExactly(t0)
        assertThat(tx { adapter.countedAt(PasswordResetRequestScope.SOURCE, key, t0.plus(hour)) }).isEmpty()
        assertThat(tx { adapter.countedAt(PasswordResetRequestScope.EMAIL, key, t0) }).isEmpty()
    }

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun database(registry: DynamicPropertyRegistry) = PostgresTestDatabase.registerR2dbc(registry)
    }
}
