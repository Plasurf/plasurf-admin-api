package com.plasurf.adminapi.support

import org.flywaydb.core.Flyway
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.springframework.test.context.DynamicPropertyRegistry
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager

/**
 * DB 테스트가 함께 쓰는 PostgreSQL. 테스트 JVM에서 한 번만 띄우고, plasurf-infra 서브모듈의 마이그레이션을 Flyway로 적용한다.
 * plasurf-api의 `PostgresTestDatabase`와 같은 방식이다. 운영에서는 migrate Job이 같은 SQL을 적용한다.
 *
 * 앱은 운영과 같은 `plasurf_admin` 역할로 접속한다. 권한은 마이그레이션이 부여하므로 운영에서 모자랄 권한은 테스트에서도 실패한다.
 * 회원 콘텐츠처럼 이 역할이 쓸 수 없는 데이터를 준비하고 결과를 확인하는 일은 [owner]로 한다.
 *
 * 쓰는 법: `@SpringBootTest` 클래스의 `@DynamicPropertySource`에서 [registerR2dbc]를 부른다.
 */
object PostgresTestDatabase {
    // plasurf-infra local/compose.yaml과 같은 이미지. 올릴 때 두 곳을 함께 바꾼다.
    private const val IMAGE = "postgres:18.7@sha256:64c8b0d31e4ab6ea665e8426ea406a94bf52de3c05b3a4a8bf713704eefa9328"
    private const val DATABASE = "plasurf"

    // 역할 이름은 plasurf-infra의 권한·행 수준 보안 SQL에 정해져 있다. 비밀번호는 테스트 컨테이너에서만 쓴다.
    private const val APP_ROLE = "plasurf_admin"
    private const val APP_PASSWORD = "test-only"

    private val container: PostgreSQLContainer by lazy {
        PostgreSQLContainer(DockerImageName.parse(IMAGE).asCompatibleSubstituteFor("postgres"))
            .withDatabaseName(DATABASE)
            .also { it.start() }
            .also(::createAppRole)
            .also { migrate(it.jdbcUrl, it) }
    }

    /** 테이블 소유자로 접속한 데이터베이스. 픽스처만 쓰고, 확인하려는 운영 코드에는 넘기지 않는다. */
    val owner: R2dbcDatabase by lazy { R2dbcDatabase.connect(url = r2dbcUrl(container.username, container.password)) }

    /** 앱 역할로, 연결 풀 없이 연결마다 새로 여는 R2DBC 주소. Spring 빈과 다른 설정의 데이터베이스로 확인할 때 쓴다. */
    fun unpooledR2dbcUrl(): String = r2dbcUrl(APP_ROLE, APP_PASSWORD)

    /** 앱을 `plasurf_admin`으로 접속시키는 Spring 설정. 앱을 직접 띄우는 테스트가 쓴다. */
    val appProperties: Map<String, String> by lazy { appProperties(DATABASE) }

    fun registerR2dbc(registry: DynamicPropertyRegistry) = appProperties.forEach { (name, value) -> registry.add(name) { value } }

    /**
     * 같은 컨테이너에 새로 만든 데이터베이스. 활성 OWNER처럼 DB 전체에 하나뿐인 상태를 바꾸는 테스트가 다른 테스트와 섞이지 않게 쓴다.
     *
     * @property owner 테이블 소유자로 접속한 데이터베이스
     * @property appProperties 앱을 `plasurf_admin`으로 접속시키는 Spring 설정
     */
    class Isolated internal constructor(
        val owner: R2dbcDatabase,
        val appProperties: Map<String, String>,
    )

    fun isolated(name: String): Isolated {
        DriverManager.getConnection(container.jdbcUrl, container.username, container.password).use { connection ->
            connection.createStatement().use { it.execute("CREATE DATABASE $name") }
        }
        migrate("jdbc:postgresql://${container.host}:${container.firstMappedPort}/$name", container)
        return Isolated(R2dbcDatabase.connect(url = r2dbcUrl(container.username, container.password, name)), appProperties(name))
    }

    private fun appProperties(database: String) =
        mapOf(
            "spring.r2dbc.url" to "r2dbc:postgresql://${container.host}:${container.firstMappedPort}/$database",
            "spring.r2dbc.username" to APP_ROLE,
            "spring.r2dbc.password" to APP_PASSWORD,
        )

    private fun r2dbcUrl(
        username: String,
        password: String,
        database: String = DATABASE,
    ) = "r2dbc:postgresql://$username:$password@${container.host}:${container.firstMappedPort}/$database"

    /** 권한을 주는 마이그레이션보다 먼저 만든다. 역할이 없으면 마이그레이션이 권한 부여를 건너뛴다. */
    private fun createAppRole(postgres: PostgreSQLContainer) {
        DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password).use { connection ->
            connection.createStatement().use { it.execute("CREATE ROLE $APP_ROLE LOGIN PASSWORD '$APP_PASSWORD'") }
        }
    }

    /** build.gradle.kts가 넘기는 마이그레이션 경로. 서브모듈이 비어 있으면 원인을 알 수 있게 바로 실패한다. */
    private fun migrationsDir(): Path {
        val path =
            System
                .getProperty("plasurf.migrations.dir")
                ?.let(Path::of)
                ?: error("plasurf.migrations.dir 시스템 속성이 없다. ./gradlew test로 실행한다.")
        check(Files.isDirectory(path) && Files.list(path).use { files -> files.findAny().isPresent }) {
            "마이그레이션이 없다: $path. git submodule update --init으로 plasurf-infra를 받는다."
        }
        return path
    }

    private fun migrate(
        jdbcUrl: String,
        postgres: PostgreSQLContainer,
    ) {
        Flyway
            .configure()
            .dataSource(jdbcUrl, postgres.username, postgres.password)
            .locations("filesystem:${migrationsDir()}")
            .load()
            .migrate()
    }
}
