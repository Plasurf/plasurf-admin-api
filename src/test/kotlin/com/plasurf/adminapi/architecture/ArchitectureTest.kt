package com.plasurf.adminapi.architecture

import com.tngtech.archunit.base.DescribedPredicate
import com.tngtech.archunit.core.domain.JavaClass
import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.ArchCondition
import com.tngtech.archunit.lang.ConditionEvents
import com.tngtech.archunit.lang.SimpleConditionEvent
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.springframework.web.server.ResponseStatusException
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZonedDateTime

/**
 * docs/architecture.md "의존 규칙"의 헥사고날 의존 규칙과 docs/conventions.md의 DTO 이름 규칙을 검사한다 (REVIEW.md R-03).
 *
 * 아직 클래스가 없는 계층이나 도메인이 있어도 규칙이 지금부터 적용되도록, 검사 대상이 비어도 통과하게 했다.
 */
class ArchitectureTest {
    private val classes: JavaClasses =
        ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages(ROOT)

    private val testClasses: JavaClasses =
        ClassFileImporter()
            .withImportOption(ImportOption.Predefined.ONLY_INCLUDE_TESTS)
            .importPackages(ROOT)

    @Test
    @DisplayName("domain은 프레임워크(Spring, Exposed, Jackson, R2DBC, Reactor)와 application·adapter·config에 의존하지 않는다")
    fun domainDependsOnlyOnItsOwnModel() {
        noClasses()
            .that()
            .resideInAPackage("$ROOT.*.domain..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                "$ROOT.*.application..",
                "$ROOT.*.adapter..",
                "$ROOT.config..",
                *FRAMEWORK_PACKAGES,
            ).allowEmptyShould(true)
            .check(classes)
    }

    @Test
    @DisplayName("application은 adapter·config와 인프라 프레임워크에 의존하지 않는다 (Spring은 stereotype만 허용)")
    fun applicationDoesNotDependOnAdaptersOrInfrastructure() {
        noClasses()
            .that()
            .resideInAPackage("$ROOT.*.application..")
            .should()
            .dependOnClassesThat(
                DescribedPredicate.or(
                    JavaClass.Predicates.resideInAnyPackage("$ROOT.*.adapter..", "$ROOT.config.."),
                    // 여기서 허용하는 Spring 타입은 @Service 같은 stereotype뿐이다.
                    JavaClass.Predicates
                        .resideInAPackage("org.springframework..")
                        .and(DescribedPredicate.not(JavaClass.Predicates.resideInAPackage("org.springframework.stereotype.."))),
                    JavaClass.Predicates.resideInAnyPackage(*NON_SPRING_FRAMEWORK_PACKAGES),
                ),
            ).allowEmptyShould(true)
            .check(classes)
    }

    @Test
    @DisplayName("inbound 어댑터는 서비스 구현체와 outbound 어댑터를 직접 쓰지 않는다")
    fun inboundAdaptersCallUseCasesOnlyThroughInboundPorts() {
        noClasses()
            .that()
            .resideInAPackage("$ROOT.*.adapter.inbound..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage("$ROOT.*.application.service..", "$ROOT.*.adapter.outbound..")
            .allowEmptyShould(true)
            .check(classes)
    }

    @Test
    @DisplayName("다른 도메인은 그 도메인의 application.port.inbound로만 참조한다")
    fun domainsReachOtherDomainsOnlyThroughInboundPorts() {
        classes()
            .that()
            .resideInAPackage("$ROOT..")
            .should(onlyReachOtherDomainsThroughInboundPorts())
            .allowEmptyShould(true)
            .check(classes)
    }

    @Test
    @DisplayName("shared는 어느 도메인에도 의존하지 않는다")
    fun sharedDoesNotDependOnAnyDomain() {
        classes()
            .that()
            .resideInAPackage("$ROOT.shared..")
            .should(notDependOnDomains())
            .allowEmptyShould(true)
            .check(classes)
    }

    @Test
    @DisplayName("Request·Response·View는 도메인의 adapter.inbound.web이나 shared의 web 패키지에 있다")
    fun webDtosLiveInInboundWebAdapters() {
        classes()
            .that()
            .resideInAPackage("$ROOT..")
            .and()
            .haveSimpleNameEndingWith("Request")
            .or()
            .haveSimpleNameEndingWith("Response")
            .or()
            .haveSimpleNameEndingWith("View")
            .should()
            .resideInAnyPackage("$ROOT.*.adapter.inbound.web..", "$ROOT.shared..web..")
            .allowEmptyShould(true)
            .check(classes)
    }

    // shared는 헥사고날 계층 대신 기능 모듈로 나누고, 프레임워크 코드는 기술 이름 패키지에만 둔다 (docs/architecture.md "shared", ADR 0007).
    @Test
    @DisplayName("shared의 프레임워크 사용은 허용한 기술 이름 패키지(web, exposed, smtp, resend) 안에서만 한다")
    fun sharedUsesFrameworksOnlyInTechnologyPackages() {
        noClasses()
            .that()
            .resideInAPackage("$ROOT.shared..")
            .and()
            .resideOutsideOfPackages(*SHARED_FRAMEWORK_PACKAGES)
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(*FRAMEWORK_PACKAGES)
            .allowEmptyShould(true)
            .check(classes)
    }

    @Test
    @DisplayName("도메인의 domain·application은 shared의 기술 이름 패키지를 쓰지 않는다")
    fun domainAndApplicationDoNotUseSharedTechnologyPackages() {
        noClasses()
            .that()
            .resideInAnyPackage("$ROOT.*.domain..", "$ROOT.*.application..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(*SHARED_TECH_PACKAGES)
            .allowEmptyShould(true)
            .check(classes)
    }

    // 업무 도메인 서비스 입장에서 shared의 포트도 바깥에 닿는 의존이라 같은 이름을 쓴다 (docs/conventions.md "헥사고날 계층").
    @Test
    @DisplayName("shared의 Port는 순수 패키지의 인터페이스이고, Adapter는 기술 이름 패키지에서 Port를 구현한다")
    fun sharedPortsAndAdaptersAreWhereTheirNamesSay() {
        classes()
            .that()
            .resideInAPackage("$ROOT.shared..")
            .and()
            .haveSimpleNameEndingWith("Port")
            .should()
            .beInterfaces()
            .andShould()
            .resideOutsideOfPackages(*SHARED_TECH_PACKAGES)
            .allowEmptyShould(true)
            .check(classes)

        classes()
            .that()
            .resideInAPackage("$ROOT.shared..")
            .and()
            .haveSimpleNameEndingWith("Adapter")
            .should()
            .resideInAnyPackage(*SHARED_TECH_PACKAGES)
            .andShould(implementAPort())
            .allowEmptyShould(true)
            .check(classes)
    }

    @Test
    @DisplayName("shared의 기능 모듈 사이에 순환 의존이 없다")
    fun sharedModulesHaveNoCycles() {
        slices()
            .matching("$ROOT.shared.(*)..")
            .should()
            .beFreeOfCycles()
            .allowEmptyShould(true)
            .check(classes)
    }

    @Test
    @DisplayName("Command·Query·Result는 application.port.inbound에 있다")
    fun useCaseInputsAndOutputsLiveInInboundPorts() {
        classes()
            .that()
            .resideInAPackage("$ROOT..")
            .and()
            .haveSimpleNameEndingWith("Command")
            .or()
            .haveSimpleNameEndingWith("Query")
            .or()
            .haveSimpleNameEndingWith("Result")
            .should()
            .resideInAPackage("$ROOT.*.application.port.inbound..")
            .allowEmptyShould(true)
            .check(classes)
    }

    // 공통 오류 처리기는 ResponseStatusException을 상태만 보고 바꾸므로, 기능 코드가 던지면 계약 오류 코드가 사라진다.
    // 기능 코드는 대신 DomainException을 던진다 (docs/conventions.md "오류 응답").
    @Test
    @DisplayName("shared 밖의 코드는 ResponseStatusException을 쓰지 않고 DomainException으로 오류를 던진다")
    fun featuresDoNotUseResponseStatusException() {
        noClasses()
            .that()
            .resideInAPackage("$ROOT..")
            .and()
            .resideOutsideOfPackage("$ROOT.shared..")
            .should()
            .dependOnClassesThat()
            .areAssignableTo(ResponseStatusException::class.java)
            .allowEmptyShould(true)
            .check(classes)
    }

    // REVIEW.md R-09: 만료 규칙을 경계값까지 테스트할 수 있도록 현재 시각은 주입한 Clock에서 읽는다.
    // Instant.now(clock)처럼 Clock을 받는 호출은 허용한다. 시스템 시계는 config.ClockConfig만 만든다.
    @Test
    @DisplayName("현재 시각은 주입한 Clock에서 읽고 Instant.now() 같은 직접 호출이나 시스템 시계 생성을 하지 않는다")
    fun currentTimeComesFromInjectedClock() {
        val noArgNow =
            listOf(
                Instant::class.java,
                LocalDateTime::class.java,
                LocalDate::class.java,
                LocalTime::class.java,
                OffsetDateTime::class.java,
                ZonedDateTime::class.java,
            )
        val rule =
            noArgNow
                .drop(1)
                .fold(
                    noClasses()
                        .that()
                        .resideInAPackage("$ROOT..")
                        .should()
                        .callMethod(noArgNow.first(), "now"),
                ) { conjunction, type -> conjunction.orShould().callMethod(type, "now") }
                .orShould()
                .callMethod(System::class.java, "currentTimeMillis")
        rule.allowEmptyShould(true).check(classes)

        noClasses()
            .that()
            .resideInAPackage("$ROOT..")
            .and()
            .doNotHaveFullyQualifiedName("$ROOT.config.ClockConfig")
            .should()
            .callMethod(Clock::class.java, "systemUTC")
            .orShould()
            .callMethod(Clock::class.java, "systemDefaultZone")
            .allowEmptyShould(true)
            .check(classes)
    }

    // Kotlin 식 본문 테스트(fun x() = runBlocking { ... })는 마지막 식에 따라 반환 타입이 Unit이 아니게 되고,
    // JUnit은 반환값이 있는 메서드를 테스트로 보지 않아 아무 표시 없이 건너뛴다 (docs/conventions.md "테스트").
    @Test
    @DisplayName("테스트 메서드는 반환 타입이 void여서 JUnit이 건너뛰지 않는다")
    fun testMethodsReturnVoid() {
        methods()
            .that()
            .areAnnotatedWith(Test::class.java)
            .or()
            .areAnnotatedWith(ParameterizedTest::class.java)
            .should()
            .haveRawReturnType(Void.TYPE)
            .check(testClasses)
    }

    @Test
    @DisplayName("최상위 패키지(도메인, shared, config) 사이에 순환 의존이 없다")
    fun topLevelPackagesHaveNoCycles() {
        slices()
            .matching("$ROOT.(*)..")
            .should()
            .beFreeOfCycles()
            .allowEmptyShould(true)
            .check(classes)
    }

    private companion object {
        const val ROOT = "com.plasurf.adminapi"

        /** 도메인이 아닌 최상위 패키지. */
        val NON_DOMAIN_PACKAGES = setOf("shared", "config")

        val NON_SPRING_FRAMEWORK_PACKAGES =
            arrayOf(
                "org.jetbrains.exposed..",
                "tools.jackson..",
                "com.fasterxml.jackson..",
                "io.r2dbc..",
                "io.micrometer..",
                "reactor..",
                "jakarta.servlet..",
                "jakarta.mail..",
                "org.eclipse.angus..",
                "ch.qos.logback..",
            )

        val FRAMEWORK_PACKAGES = arrayOf("org.springframework..", *NON_SPRING_FRAMEWORK_PACKAGES)

        /** shared에서 프레임워크를 쓸 수 있는 기술 이름 패키지. 프레임워크를 쓰는 새 기술을 shared에 들이면 여기에 더한다. */
        val SHARED_FRAMEWORK_PACKAGES =
            arrayOf(
                "$ROOT.shared..web..",
                "$ROOT.shared..exposed..",
                "$ROOT.shared..smtp..",
                "$ROOT.shared..resend..",
                "$ROOT.shared..iam..",
                "$ROOT.shared..metadata..",
                "$ROOT.shared..micrometer..",
                "$ROOT.shared..logback..",
                "$ROOT.shared.metrics.google..",
            )

        /** shared의 기술 이름 패키지 전체. `gcs`는 JDK만 쓰지만, 도메인이 직접 쓰지 못하게 여기에 둔다. */
        val SHARED_TECH_PACKAGES = arrayOf(*SHARED_FRAMEWORK_PACKAGES, "$ROOT.shared..gcs..")

        fun implementAPort() =
            object : ArchCondition<JavaClass>("implement an interface whose name ends with Port") {
                override fun check(
                    item: JavaClass,
                    events: ConditionEvents,
                ) {
                    if (item.allRawInterfaces.none { it.simpleName.endsWith("Port") }) {
                        events.add(SimpleConditionEvent.violated(item, "${item.name} does not implement a Port"))
                    }
                }
            }

        /** ROOT 바로 아래 최상위 패키지 이름(예: "auth"). ROOT 자체나 ROOT 밖의 클래스면 null. */
        fun topLevelPackage(javaClass: JavaClass): String? =
            javaClass.packageName
                .removePrefix("$ROOT.")
                .takeIf { javaClass.packageName.startsWith("$ROOT.") }
                ?.substringBefore('.')

        fun domainOf(javaClass: JavaClass): String? = topLevelPackage(javaClass)?.takeUnless { it in NON_DOMAIN_PACKAGES }

        fun onlyReachOtherDomainsThroughInboundPorts() =
            object : ArchCondition<JavaClass>("only depend on other domains through their application.port.inbound") {
                override fun check(
                    item: JavaClass,
                    events: ConditionEvents,
                ) {
                    // shared는 따로 검사하고, config는 빈을 조립하므로 어느 도메인이든 참조할 수 있다.
                    val source = domainOf(item) ?: return
                    item.directDependenciesFromSelf
                        .filter { dependency ->
                            val target = domainOf(dependency.targetClass)
                            target != null &&
                                target != source &&
                                !dependency.targetClass.packageName.startsWith("$ROOT.$target.application.port.inbound")
                        }.forEach { dependency -> events.add(SimpleConditionEvent.violated(item, dependency.description)) }
                }
            }

        fun notDependOnDomains() =
            object : ArchCondition<JavaClass>("not depend on any domain package") {
                override fun check(
                    item: JavaClass,
                    events: ConditionEvents,
                ) {
                    item.directDependenciesFromSelf
                        .filter { domainOf(it.targetClass) != null }
                        .forEach { events.add(SimpleConditionEvent.violated(item, it.description)) }
                }
            }
    }
}
