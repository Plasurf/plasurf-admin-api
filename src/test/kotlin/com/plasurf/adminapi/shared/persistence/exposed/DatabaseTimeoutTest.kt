package com.plasurf.adminapi.shared.persistence.exposed

import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.shared.error.ServiceUnavailableException
import com.plasurf.adminapi.shared.persistence.TransactionPort
import com.plasurf.adminapi.support.AdminFixtures
import com.plasurf.adminapi.support.PostgresTestDatabase
import com.plasurf.adminapi.support.TaxonomyFixtures
import com.plasurf.adminapi.support.TaxonomyFixtures.Companion.uniqueCode
import com.plasurf.adminapi.taxonomy.adapter.inbound.web.TaxonomyApiClient
import io.r2dbc.spi.R2dbcException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.statements.StatementType
import org.jetbrains.exposed.v1.r2dbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.r2dbc.transactions.suspendTransaction
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.http.HttpMethod
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import tools.jackson.databind.json.JsonMapper
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

// 실제 PostgreSQL에서 시간 제한이 걸리는지 확인한다. 연결이 하나뿐이라, 제한에 걸린 연결이 돌아오지 않으면 다음 조회가 실패한다.
// plasurf-docs design/api/README.md "오류와 재시도"
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "spring.r2dbc.pool.max-size=1",
        "spring.r2dbc.pool.max-acquire-time=1s",
        "plasurf.database.lock-timeout=300ms",
        "plasurf.database.statement-timeout=1s",
        "plasurf.database.idle-in-transaction-timeout=400ms",
    ],
)
class DatabaseTimeoutTest {
    @LocalServerPort
    private var port: Int = 0

    @Autowired
    private lateinit var jsonMapper: JsonMapper

    @Autowired
    private lateinit var transactions: TransactionPort

    private val taxonomy = TaxonomyFixtures()

    @Test
    @DisplayName("다른 트랜잭션이 잠근 행을 고치는 요청은 503 SERVICE_UNAVAILABLE이고, 잠금이 풀리면 같은 요청이 성공한다")
    fun lockTimeoutIsServiceUnavailable() {
        val admins = AdminFixtures()
        val token = admins.sessionOf(runBlocking { admins.createAdmin(activeRoles = setOf(AdminRole.SUPERADMIN)) }.id)
        val api = TaxonomyApiClient(port, jsonMapper)
        val code = uniqueCode()
        val path = "/api/v1/place-categories/$code"
        val rename = """{"name":"새 이름"}"""

        runBlocking {
            taxonomy.createCategory(code, name = "옛 이름")
            suspendTransaction(db = PostgresTestDatabase.owner) {
                lockCategory(code)
                api.error(503, "SERVICE_UNAVAILABLE", HttpMethod.PATCH, path, token, rename)
            }
            assertThat(taxonomy.storedCategory(code)!!.name).isEqualTo("옛 이름")
        }

        api.success(200, HttpMethod.PATCH, path, token, rename)
    }

    // 문장 시한도 같은 503이 되므로, 잠금 시한이 먼저 끊었는지는 SQLSTATE로 가린다.
    @Test
    @DisplayName("잠금을 기다리는 문장은 문장 시한이 아니라 잠금 시한이 끊는다")
    fun lockTimeoutFiresFirst() {
        val code = uniqueCode()

        val failure =
            runBlocking {
                taxonomy.createCategory(code)
                suspendTransaction(db = PostgresTestDatabase.owner) {
                    lockCategory(code)
                    runCatching { renameCategory(code) }.exceptionOrNull()
                }
            }

        assertThat(failure).isInstanceOf(ServiceUnavailableException::class.java)
        assertThat(sqlStatesOf(failure)).contains("55P03").doesNotContain("57014")
    }

    @Test
    @DisplayName("문장 실행 시간을 넘기면 앞서 저장한 것까지 롤백하고, 연결을 다시 쓸 수 있다")
    fun statementTimeoutRollsBack() {
        val code = uniqueCode()

        val failure =
            runBlocking {
                taxonomy.createCategory(code, name = "옛 이름")
                runCatching {
                    transactions.inTransaction {
                        TransactionManager.current().exec("UPDATE place_categories SET name = '새 이름' WHERE code = '$code'")
                        ask("SELECT pg_sleep(5)::text")
                    }
                }.exceptionOrNull()
            }

        assertThat(failure).isInstanceOf(ServiceUnavailableException::class.java)
        assertThat(sqlStatesOf(failure)).contains("57014")
        assertThat(runBlocking { taxonomy.storedCategory(code) }!!.name).isEqualTo("옛 이름")
        assertUsable()
    }

    @Test
    @DisplayName("연결을 얻지 못하고 시간이 지나도 서비스 이용 불가로 알린다")
    fun acquireTimeoutIsServiceUnavailable() {
        val failure =
            whileConnectionHeld {
                runCatching { transactions.inTransaction { ask("SELECT 'next'") } }.exceptionOrNull()
            }

        assertThat(failure).isInstanceOf(ServiceUnavailableException::class.java)
        assertUsable()
    }

    // 세션을 확인하지 못한 것과 세션이 없는 것은 다르다. 401이면 DB가 잠깐 느릴 때 관리자가 로그아웃된 것처럼 보인다.
    @Test
    @DisplayName("세션을 확인하다 시한을 넘긴 요청은 401이 아니라 503 SERVICE_UNAVAILABLE이고, 연결이 풀리면 같은 세션으로 성공한다")
    fun sessionCheckTimeoutIsServiceUnavailable() {
        val admins = AdminFixtures()
        val token = admins.sessionOf(runBlocking { admins.createAdmin(activeRoles = setOf(AdminRole.SUPERADMIN)) }.id)
        val api = TaxonomyApiClient(port, jsonMapper)
        val path = "/api/v1/place-categories"

        whileConnectionHeld { api.error(503, "SERVICE_UNAVAILABLE", HttpMethod.GET, path, token) }

        api.success(200, HttpMethod.GET, path, token)
    }

    @Test
    @DisplayName("트랜잭션을 연 채 멈추면 DB가 연결을 끊고, 다음 요청은 새 연결로 처리한다")
    fun idleTransactionIsClosed() {
        val failure =
            runBlocking {
                runCatching {
                    transactions.inTransaction {
                        ask("SELECT 'first'")
                        delay(1_500)
                        ask("SELECT 'second'")
                    }
                }.exceptionOrNull()
            }

        assertThat(failure).isNotNull()
        assertUsable()
    }

    /** 하나뿐인 연결을 다른 트랜잭션이 쥔 동안 [block]을 실행한다. */
    private fun <T> whileConnectionHeld(block: suspend () -> T): T =
        runBlocking {
            val held = CompletableDeferred<Unit>()
            val finished = CompletableDeferred<Unit>()
            // [block]이 스레드를 막아도 문장을 계속 보내도록 다른 스레드에서 돌린다.
            val holder =
                async(Dispatchers.IO) {
                    transactions.inTransaction {
                        // 연결은 첫 문장에서 얻는다. 멈춘 트랜잭션으로 끊기지 않게 문장을 계속 보낸다.
                        ask("SELECT 'busy'")
                        held.complete(Unit)
                        // 연결 대기 시한이 없어도 테스트가 멈추지 않고 실패하게, 5초가 지나면 연결을 놓는다.
                        val started = TimeSource.Monotonic.markNow()
                        while (!finished.isCompleted && started.elapsedNow() < 5.seconds) {
                            ask("SELECT 'busy'")
                            delay(50)
                        }
                    }
                }
            held.await()
            try {
                block()
            } finally {
                finished.complete(Unit)
                holder.await()
            }
        }

    private fun assertUsable() {
        assertThat(runBlocking { transactions.inTransaction { ask("SELECT 'ok'") } }).isEqualTo("ok")
    }

    private suspend fun lockCategory(code: String) = ask("SELECT code FROM place_categories WHERE code = '$code' FOR UPDATE")

    private suspend fun renameCategory(code: String) =
        transactions.inTransaction {
            TransactionManager.current().exec("UPDATE place_categories SET name = '새 이름' WHERE code = '$code'")
        }

    private fun sqlStatesOf(failure: Throwable?): List<String> =
        generateSequence(failure) { it.cause }.filterIsInstance<R2dbcException>().mapNotNull { it.sqlState }.toList()

    private suspend fun ask(sql: String): String? =
        TransactionManager.current().exec(sql, explicitStatementType = StatementType.SELECT) { it.get(0, String::class.java) }!!.single()

    private companion object {
        @JvmStatic
        @DynamicPropertySource
        fun database(registry: DynamicPropertyRegistry) = PostgresTestDatabase.registerR2dbc(registry)
    }
}
