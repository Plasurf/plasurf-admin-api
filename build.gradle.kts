plugins {
    kotlin("jvm") version "2.4.21"
    kotlin("plugin.spring") version "2.4.21"
    id("org.springframework.boot") version "4.2.0"
    id("io.spring.dependency-management") version "1.1.7"
}

group = "com.plasurf"
version = "0.0.1-SNAPSHOT"

java {
    toolchain { languageVersion = JavaLanguageVersion.of(21) }
}

repositories { mavenCentral() }

val exposedVersion = "1.6.1"

dependencies {
    // Kotlin
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-reactor")
    // 요청 ID 같은 로그 값(MDC)이 코루틴을 따라가게 한다. 버전은 Spring Boot BOM이 정한다.
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-slf4j")

    // Web
    implementation("org.springframework.boot:spring-boot-starter-webflux")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("tools.jackson.module:jackson-module-kotlin")

    // Security
    implementation("org.springframework.boot:spring-boot-starter-security")
    // 관리자 비밀번호 Argon2id. Spring Security Argon2PasswordEncoder가 Bouncy Castle 구현을 쓴다.
    // plasurf-api와 같은 버전이다. Boot BOM에 없어 버전을 적는다.
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")

    // Mail: 관리자 초대·비밀번호 재설정 메일 SMTP 발송(shared/mail/smtp). 로컬은 Mailpit.
    implementation("org.springframework.boot:spring-boot-starter-mail")
    // SMTP 응답 코드를 읽는 예외 타입을 쓴다. 버전은 Spring Boot BOM이 정한다.
    implementation("org.eclipse.angus:angus-mail")

    // Database
    implementation("org.springframework.boot:spring-boot-starter-r2dbc")
    implementation("org.jetbrains.exposed:exposed-core:$exposedVersion")
    implementation("org.jetbrains.exposed:exposed-r2dbc:$exposedVersion")
    implementation("org.jetbrains.exposed:exposed-java-time:$exposedVersion")
    runtimeOnly("org.postgresql:r2dbc-postgresql")
    runtimeOnly("io.r2dbc:r2dbc-pool")

    // Observability
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    // 앱 지표를 OTLP로 Google Telemetry API에 보낸다(shared/metrics/google). 버전은 Spring Boot BOM이 정한다.
    implementation("org.springframework.boot:spring-boot-opentelemetry")
    implementation("io.micrometer:micrometer-registry-otlp")

    // Test: Spring
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-starter-webflux-test")
    testImplementation("org.springframework.boot:spring-boot-starter-security-test")

    // Test: Kotlin
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")

    // Test: Architecture
    testImplementation("com.tngtech.archunit:archunit-junit5:1.5.1")

    // Test: Database
    // 연결 풀 지표 테스트가 풀을 직접 만든다. 운영 코드는 Spring Boot가 만든 풀만 쓴다.
    testImplementation("io.r2dbc:r2dbc-pool")
    // 테스트 DB에 plasurf-infra 마이그레이션을 Flyway(JDBC)로 적용한다. 운영 마이그레이션은 migrate Job이 하므로 앱에는 넣지 않는다.
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testImplementation("org.flywaydb:flyway-core")
    testImplementation("org.flywaydb:flyway-database-postgresql")
    testRuntimeOnly("org.postgresql:postgresql")
}

kotlin { compilerOptions { freeCompilerArgs.addAll("-Xjsr305=strict") } }
val migrationsDir = layout.projectDirectory.dir("plasurf-infra/migrations/sql")

tasks.withType<Test> {
    useJUnitPlatform()
    // DB 테스트(PostgresTestDatabase)가 적용할 마이그레이션 경로. 마이그레이션이 바뀌면 테스트를 다시 돌린다.
    systemProperty("plasurf.migrations.dir", migrationsDir.asFile.absolutePath)
    inputs.dir(migrationsDir).withPathSensitivity(PathSensitivity.RELATIVE).optional()
}

// ktlint: CLI를 별도 JVM에서 실행한다.
// Gradle 플러그인은 Kotlin 2.4 빌드 클래스패스와 충돌하고, 일반 configuration은 Spring 의존성 관리가
// ktlint 내부 Kotlin 컴파일러 버전을 올려버리므로 관리 대상이 아닌 detached configuration으로 받는다.
val ktlint =
    configurations.detachedConfiguration(dependencies.create("com.pinterest.ktlint:ktlint-cli:1.8.0")).apply {
        attributes {
            attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
            attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
            attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
            attribute(TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE, objects.named(TargetJvmEnvironment.STANDARD_JVM))
            attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.EXTERNAL))
        }
    }

val ktlintSources = listOf("src/**/*.kt", "*.kts")

val ktlintCheck by tasks.registering(JavaExec::class) {
    group = "verification"
    description = "ktlint로 Kotlin 코드 스타일을 검사한다."
    classpath = ktlint
    mainClass = "com.pinterest.ktlint.Main"
    args = ktlintSources
}

val ktlintFormat by tasks.registering(JavaExec::class) {
    group = "formatting"
    description = "ktlint로 Kotlin 코드 스타일을 자동 수정한다."
    classpath = ktlint
    mainClass = "com.pinterest.ktlint.Main"
    jvmArgs("--add-opens=java.base/java.lang=ALL-UNNAMED")
    args = listOf("-F") + ktlintSources
}

tasks.check { dependsOn(ktlintCheck) }
