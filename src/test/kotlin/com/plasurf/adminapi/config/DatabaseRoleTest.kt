package com.plasurf.adminapi.config

import com.plasurf.adminapi.support.PostgresTestDatabase
import kotlinx.coroutines.flow.single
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

// 테스트의 앱이 운영과 같은 DB 역할로 도는지 확인한다. 이 전제가 깨지면 권한 부족이 테스트에서 드러나지 않는다.
// plasurf-docs infrastructure/postgresql.md "접근과 권한"
@SpringBootTest
class DatabaseRoleTest {
    @Autowired
    private lateinit var database: R2dbcDatabase

    private fun ask(sql: String): Boolean =
        runBlocking {
            suspendTransaction(db = database) { exec(sql) { it.get(0, java.lang.Boolean::class.java) == true }!!.single()!! }
        }

    @Test
    @DisplayName("앱은 plasurf_admin으로 접속하고, 슈퍼유저가 아니며, 회원 글을 바꾸거나 회원 비밀번호를 읽을 수 없다")
    fun connectsAsRestrictedRole() {
        assertThat(ask("SELECT current_user = 'plasurf_admin'")).isTrue()
        assertThat(ask("SELECT rolsuper OR rolbypassrls FROM pg_roles WHERE rolname = current_user")).isFalse()
        assertThat(ask("SELECT has_table_privilege('posts', 'SELECT')")).isTrue()
        // 일부 열에만 준 권한도 찾는다. DELETE는 열 단위 권한이 없어 테이블로 확인한다.
        assertThat(ask("SELECT has_any_column_privilege('posts', 'INSERT')")).isFalse()
        // 제한할 대상을 FOR SHARE로 잠그려고 id에만 UPDATE 권한이 있다. 회원 자료의 내용은 바꿀 수 없다.
        listOf("posts", "profiles", "profile_places").forEach { table ->
            assertThat(
                ask(
                    "SELECT bool_and(has_column_privilege('$table', attname, 'UPDATE') = (attname = 'id')) FROM pg_attribute " +
                        "WHERE attrelid = '$table'::regclass AND attnum > 0 AND NOT attisdropped",
                ),
            ).`as`(table).isTrue()
        }
        assertThat(ask("SELECT has_table_privilege('posts', 'DELETE')")).isFalse()
        assertThat(ask("SELECT has_any_column_privilege('password_credentials', 'SELECT')")).isFalse()
    }

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun database(registry: DynamicPropertyRegistry) = PostgresTestDatabase.registerR2dbc(registry)
    }
}
