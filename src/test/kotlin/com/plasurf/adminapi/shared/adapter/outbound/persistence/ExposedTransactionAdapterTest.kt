package com.plasurf.adminapi.shared.adapter.outbound.persistence

import com.plasurf.adminapi.shared.application.port.outbound.TransactionPort
import com.plasurf.adminapi.support.PostgresTestDatabase
import io.r2dbc.spi.IsolationLevel
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabaseConfig
import org.jetbrains.exposed.v1.r2dbc.insert
import org.jetbrains.exposed.v1.r2dbc.selectAll
import org.jetbrains.exposed.v1.r2dbc.transactions.TransactionManager
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

// 실제 PostgreSQL 18.7에 plasurf-infra 마이그레이션을 적용한 DB로 트랜잭션 포트의 커밋·롤백을 확인한다.
@SpringBootTest
class ExposedTransactionAdapterTest {
    @Autowired
    private lateinit var transactions: TransactionPort

    @Test
    @DisplayName("마이그레이션으로 만든 관리자 테이블을 Exposed R2DBC로 조회할 수 있다")
    fun migratedTablesAreReadable() =
        runTest {
            val count = transactions.inTransaction { AdminAccounts.selectAll().count() }

            // 다른 DB 테스트가 같은 컨테이너에 계정을 넣으므로 행 수는 정하지 않고 조회가 되는지만 본다.
            assertThat(count).isNotNegative()
        }

    @Test
    @DisplayName("블록이 정상으로 끝나면 커밋해 다음 트랜잭션에서 보인다")
    fun commitsWhenBlockCompletes() =
        runTest {
            val code = uniqueCode()

            transactions.inTransaction { insertRole(code) }

            assertThat(roleCount(code)).isEqualTo(1)
        }

    @Test
    @DisplayName("블록이 예외를 던지면 롤백하고 같은 예외를 다시 던진다")
    fun rollsBackAndRethrowsWhenBlockFails() =
        runTest {
            val code = uniqueCode()

            val failure =
                runCatching {
                    transactions.inTransaction {
                        insertRole(code)
                        throw IllegalStateException("의도한 실패")
                    }
                }.exceptionOrNull()

            assertThat(failure).isInstanceOf(IllegalStateException::class.java).hasMessage("의도한 실패")
            assertThat(roleCount(code)).isZero()
        }

    @Test
    @DisplayName("열린 트랜잭션 안에서 다시 부르면 바깥 트랜잭션에 합류해 함께 롤백된다")
    fun nestedCallJoinsOuterTransaction() =
        runTest {
            val code = uniqueCode()

            runCatching {
                transactions.inTransaction {
                    transactions.inTransaction { insertRole(code) }
                    throw IllegalStateException("바깥 실패")
                }
            }

            assertThat(roleCount(code)).isZero()
        }

    // 롤백 결과만 보면 안쪽이 따로 열렸다가 함께 실패한 경우와 구분되지 않아, 같은 트랜잭션 객체인지도 확인한다.
    @Test
    @DisplayName("열린 트랜잭션 안에서 다시 부르면 새 트랜잭션을 열지 않고 같은 트랜잭션을 쓴다")
    fun nestedCallUsesSameTransaction() =
        runTest {
            val (outer, inner) =
                transactions.inTransaction {
                    val outer = TransactionManager.current()
                    outer to transactions.inTransaction { TransactionManager.current() }
                }

            assertThat(inner).isSameAs(outer)
        }

    // Exposed는 트랜잭션마다 자기 기본 격리 수준을 지정한다. 그 기본값을 SERIALIZABLE로 둔 데이터베이스에서도
    // 어댑터가 READ COMMITTED로 여는지 확인해, 어댑터가 격리 수준을 직접 지정하는지 검사한다.
    @Test
    @DisplayName("데이터베이스 설정의 기본 격리 수준과 관계없이 트랜잭션은 READ COMMITTED로 열린다")
    fun opensTransactionsWithReadCommitted() =
        runTest {
            val serializableByDefault =
                R2dbcDatabase.connect(
                    url = PostgresTestDatabase.unpooledR2dbcUrl(),
                    databaseConfig = R2dbcDatabaseConfig { defaultR2dbcIsolationLevel = IsolationLevel.SERIALIZABLE },
                )
            val adapter = ExposedTransactionAdapter(serializableByDefault)

            val level =
                adapter.inTransaction {
                    TransactionManager
                        .current()
                        .exec("SHOW transaction_isolation") { row -> row.get(0, String::class.java) }
                        ?.single()
                }

            assertThat(level).isEqualTo("read committed")
        }

    private suspend fun insertRole(code: String) {
        AdminRoles.insert {
            it[AdminRoles.code] = code
            it[name] = "테스트 역할"
            it[createdAt] = OffsetDateTime.of(2026, 12, 12, 0, 0, 0, 0, ZoneOffset.UTC)
        }
    }

    private suspend fun roleCount(code: String): Long =
        transactions.inTransaction { AdminRoles.selectAll().where { AdminRoles.code eq code }.count() }

    private fun uniqueCode() = "TEST_${UUID.randomUUID().toString().take(8).uppercase()}"

    // 실제 테이블 정의는 해당 도메인의 persistence 어댑터에 둔다. 여기서는 트랜잭션 확인에 필요한 열만 정의한다.
    private object AdminRoles : Table("admin_roles") {
        val code = text("code")
        val name = text("name")
        val createdAt = timestampWithTimeZone("created_at")
    }

    private object AdminAccounts : Table("admin_accounts") {
        val id = uuid("id")
    }

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun database(registry: DynamicPropertyRegistry) = PostgresTestDatabase.registerR2dbc(registry)
    }
}
