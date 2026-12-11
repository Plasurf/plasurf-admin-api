package com.plasurf.adminapi.support

import org.flywaydb.core.Flyway
import org.springframework.test.context.DynamicPropertyRegistry
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import java.nio.file.Files
import java.nio.file.Path

/**
 * DB 테스트가 함께 쓰는 PostgreSQL. 테스트 JVM에서 한 번만 띄우고, plasurf-infra 서브모듈의 마이그레이션을 Flyway로 적용한다.
 * plasurf-api의 `PostgresTestDatabase`와 같은 방식이다. 운영에서는 migrate Job이 같은 SQL을 적용한다.
 *
 * 컨테이너의 기본 계정은 PostgreSQL 관리자 계정이라 운영 계정의 권한 부족은 드러나지 않는다 (REVIEW.md 알려진 예외 E-02).
 *
 * 쓰는 법: `@SpringBootTest` 클래스의 `@DynamicPropertySource`에서 [registerR2dbc]를 부른다.
 */
object PostgresTestDatabase {
    // plasurf-infra local/compose.yaml과 같은 이미지. 올릴 때 두 곳을 함께 바꾼다.
    private const val IMAGE = "postgres:18.7@sha256:64c8b0d31e4ab6ea665e8426ea406a94bf52de3c05b3a4a8bf713704eefa9328"
    private const val DATABASE = "plasurf"

    private val container: PostgreSQLContainer by lazy {
        PostgreSQLContainer(DockerImageName.parse(IMAGE).asCompatibleSubstituteFor("postgres"))
            .withDatabaseName(DATABASE)
            .also { it.start() }
            .also(::migrate)
    }

    /** 연결 풀 없이 연결마다 새로 여는 R2DBC 주소. Spring 빈과 다른 설정의 데이터베이스로 확인할 때 쓴다. */
    fun unpooledR2dbcUrl(): String =
        "r2dbc:postgresql://${container.username}:${container.password}@${container.host}:${container.firstMappedPort}/$DATABASE"

    fun registerR2dbc(registry: DynamicPropertyRegistry) {
        registry.add("spring.r2dbc.url") { "r2dbc:postgresql://${container.host}:${container.firstMappedPort}/$DATABASE" }
        registry.add("spring.r2dbc.username") { container.username }
        registry.add("spring.r2dbc.password") { container.password }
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

    private fun migrate(postgres: PostgreSQLContainer) {
        Flyway
            .configure()
            .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
            .locations("filesystem:${migrationsDir()}")
            .load()
            .migrate()
    }
}
