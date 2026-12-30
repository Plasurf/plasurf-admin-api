package com.plasurf.adminapi.auth.adapter.outbound.persistence

import com.plasurf.adminapi.auth.domain.LoginThrottleKeys
import com.plasurf.adminapi.auth.domain.LoginThrottleRule
import com.plasurf.adminapi.auth.domain.LoginThrottleRules
import com.plasurf.adminapi.auth.domain.LoginThrottleScope
import com.plasurf.adminapi.support.PostgresTestDatabase
import com.plasurf.adminapi.support.awaitBlockedByThisTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.singleOrNull
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.jetbrains.exposed.v1.r2dbc.selectAll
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

// 실패 누적 SQL의 규칙을 실제 PostgreSQL에서 확인한다. 기준은 확인하기 쉽게 작은 값으로 둔다(3회, 15분 구간, 1분 → 최대 4분).
// plasurf-docs design/authentication.md "로그인 실패 제한", design/data-model.md login_throttles
@SpringBootTest
class LoginThrottlePersistenceAdapterTest {
    @Autowired
    private lateinit var database: R2dbcDatabase

    private val rule = LoginThrottleRule(3, Duration.ofMinutes(15), Duration.ofMinutes(1), Duration.ofMinutes(4))
    private val adapter = LoginThrottlePersistenceAdapter(LoginThrottleRules(account = rule, source = rule))
    private val keys = LoginThrottleKeys(randomKey(), randomKey())
    private val t0 = Instant.parse("2026-12-15T00:00:00Z")

    private fun <T> tx(block: suspend () -> T): T = runBlocking { suspendTransaction(db = database) { block() } }

    private fun fail(at: Instant) = tx { adapter.recordFailure(keys, at) }

    private fun accountRow() =
        tx {
            LoginThrottlesTable
                .selectAll()
                .where { (LoginThrottlesTable.scopeType eq "ACCOUNT") and (LoginThrottlesTable.scopeKey eq keys.account) }
                .singleOrNull()
                ?.let { row ->
                    Row(
                        realm = row[LoginThrottlesTable.realm],
                        windowStartedAt = row[LoginThrottlesTable.windowStartedAt].toInstant(),
                        failureCount = row[LoginThrottlesTable.failureCount],
                        penaltyLevel = row[LoginThrottlesTable.penaltyLevel],
                        blockedUntil = row[LoginThrottlesTable.blockedUntil]?.toInstant(),
                        lastFailedAt = row[LoginThrottlesTable.lastFailedAt].toInstant(),
                        expiresAt = row[LoginThrottlesTable.expiresAt].toInstant(),
                    )
                }
        }

    @Test
    @DisplayName("구간 안에서 기준 횟수째 실패하면 횟수를 0으로 돌리고 단계를 올려 첫 대기만큼 막으며, ADMIN 행에만 쓴다")
    fun blocksAtThreshold() {
        fail(t0)
        fail(t0.plusSeconds(10))
        assertThat(accountRow()!!.failureCount).isEqualTo(2)
        assertThat(tx { adapter.latestBlockEnd(keys, t0.plusSeconds(15)) }).isNull()

        fail(t0.plusSeconds(20))

        val row = accountRow()!!
        assertThat(row.realm).isEqualTo("ADMIN")
        assertThat(row.failureCount).isZero()
        assertThat(row.penaltyLevel).isEqualTo(1)
        assertThat(row.blockedUntil).isEqualTo(t0.plusSeconds(80))
        assertThat(row.expiresAt).isEqualTo(t0.plusSeconds(20).plus(Duration.ofHours(24)))
        assertThat(tx { adapter.latestBlockEnd(keys, t0.plusSeconds(30)) }).isEqualTo(t0.plusSeconds(80))
        assertThat(tx { adapter.latestBlockEnd(keys, t0.plusSeconds(80)) }).isNull()
    }

    @Test
    @DisplayName("차단 중인 시도는 집계하지 않는다")
    fun blockedAttemptsAreNotCounted() {
        repeat(3) { fail(t0.plusSeconds(it.toLong())) }
        val blocked = accountRow()

        fail(t0.plusSeconds(30))

        assertThat(accountRow()).isEqualTo(blocked)
    }

    // plasurf-docs infrastructure/operations.md "앱에서 보내는 지표": 새 차단이 시작된 때만 센다.
    @Test
    @DisplayName("새 차단이 시작된 실패만 그 대상을 돌려주고, 차단 중인 시도와 다른 대상은 돌려주지 않는다")
    fun reportsNewlyBlockedScopes() {
        assertThat(fail(t0)).isEmpty()
        assertThat(fail(t0.plusSeconds(1))).isEmpty()
        assertThat(fail(t0.plusSeconds(2))).containsExactlyInAnyOrder(LoginThrottleScope.ACCOUNT, LoginThrottleScope.SOURCE)
        assertThat(fail(t0.plusSeconds(3))).isEmpty()

        // 다른 이메일로 같은 출처에서 실패한다. 출처는 차단이 끝난 뒤 다시 세 번째에 막힌다.
        val otherAccount = LoginThrottleKeys(randomKey(), keys.source)
        val later = t0.plusSeconds(100)
        assertThat(fail(later)).isEmpty()
        assertThat(tx { adapter.recordFailure(otherAccount, later.plusSeconds(1)) }).isEmpty()
        assertThat(tx { adapter.recordFailure(otherAccount, later.plusSeconds(2)) }).containsExactly(LoginThrottleScope.SOURCE)
    }

    @Test
    @DisplayName("반복 차단마다 대기가 두 배가 되고 최대 대기에서 멈춘다")
    fun penaltyDoublesUpToMax() {
        var at = t0
        val waits =
            (1..4).map {
                repeat(3) {
                    fail(at)
                    at = at.plusSeconds(1)
                }
                val row = accountRow()!!
                val wait = Duration.between(row.lastFailedAt, row.blockedUntil)
                at = row.blockedUntil!!
                wait
            }

        assertThat(waits).containsExactly(Duration.ofMinutes(1), Duration.ofMinutes(2), Duration.ofMinutes(4), Duration.ofMinutes(4))
    }

    @Test
    @DisplayName("집계 구간이 지나면 이번 실패로 구간과 횟수를 새로 시작한다")
    fun windowRestarts() {
        fail(t0)
        fail(t0.plusSeconds(60))

        fail(t0.plus(Duration.ofMinutes(15)))

        val row = accountRow()!!
        assertThat(row.failureCount).isEqualTo(1)
        assertThat(row.windowStartedAt).isEqualTo(t0.plus(Duration.ofMinutes(15)))
        assertThat(row.blockedUntil).isNull()
    }

    @Test
    @DisplayName("보관 기한이 지난 행은 정리된 것과 같게 보고 단계도 처음부터 센다")
    fun expiredRowStartsOver() {
        repeat(3) { fail(t0.plusSeconds(it.toLong())) }
        val later = t0.plus(Duration.ofHours(25))

        fail(later)

        val row = accountRow()!!
        assertThat(row.failureCount).isEqualTo(1)
        assertThat(row.penaltyLevel).isZero()
        assertThat(row.blockedUntil).isNull()
        assertThat(row.windowStartedAt).isEqualTo(later)
    }

    @Test
    @DisplayName("성공 처리는 ACCOUNT 집계만 지우고 SOURCE 집계는 남긴다")
    fun clearAccountKeepsSource() {
        repeat(3) { fail(t0.plusSeconds(it.toLong())) }

        tx { adapter.clearAccount(keys.account) }

        assertThat(accountRow()).isNull()
        assertThat(tx { adapter.latestBlockEnd(keys, t0.plusSeconds(5)) }).isEqualTo(t0.plusSeconds(62))
    }

    @Test
    @DisplayName("같은 키를 잠근 트랜잭션이 있으면 다음 잠금은 그 트랜잭션이 끝날 때까지 기다린다")
    fun lockSerializesSameKeys() =
        runBlocking<Unit>(Dispatchers.IO) {
            val next =
                suspendTransaction(db = database) {
                    adapter.lock(keys)
                    async { suspendTransaction(db = database) { adapter.lock(keys) } }.also { awaitBlockedByThisTransaction(it) }
                }

            next.await()
        }

    private data class Row(
        val realm: String,
        val windowStartedAt: Instant,
        val failureCount: Int,
        val penaltyLevel: Int,
        val blockedUntil: Instant?,
        val lastFailedAt: Instant,
        val expiresAt: Instant,
    )

    companion object {
        private val random = SecureRandom()

        private fun randomKey() = ByteArray(32).also(random::nextBytes)

        @JvmStatic
        @DynamicPropertySource
        fun database(registry: DynamicPropertyRegistry) = PostgresTestDatabase.registerR2dbc(registry)
    }
}
