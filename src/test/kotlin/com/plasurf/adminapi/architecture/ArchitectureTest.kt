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
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.web.server.ResponseStatusException
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZonedDateTime

/**
 * Enforces the hexagonal dependency rules in docs/architecture.md ("의존 규칙") and the DTO naming
 * rules in docs/conventions.md (REVIEW.md R-03).
 *
 * Rules allow empty matches so they already apply while some layers or domains have no classes yet.
 */
class ArchitectureTest {
    private val classes: JavaClasses =
        ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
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
                    // Spring stereotypes such as @Service are the only Spring types allowed here.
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
    @DisplayName("Request·Response·View는 adapter.inbound.web에 있다")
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
            .resideInAPackage("$ROOT.*.adapter.inbound.web..")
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

    // The shared error handler maps ResponseStatusException by status only, so a feature throwing it would lose its
    // contract error code. Features throw DomainException instead (docs/conventions.md "오류 응답").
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

    // REVIEW.md R-09: read the current time from the injected Clock so expiry rules are testable at their boundaries.
    // Overloads that take a Clock, e.g. Instant.now(clock), stay allowed. config.ClockConfig creates the only system clock.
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

        /** Top-level packages that are not domains. */
        val NON_DOMAIN_PACKAGES = setOf("shared", "config")

        val NON_SPRING_FRAMEWORK_PACKAGES =
            arrayOf(
                "org.jetbrains.exposed..",
                "tools.jackson..",
                "com.fasterxml.jackson..",
                "io.r2dbc..",
                "reactor..",
                "jakarta.servlet..",
            )

        val FRAMEWORK_PACKAGES = arrayOf("org.springframework..", *NON_SPRING_FRAMEWORK_PACKAGES)

        /** Returns the top-level package under ROOT (e.g. "auth"), or null for ROOT itself or classes outside it. */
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
                    // shared has its own rule; config wires beans and may reference any domain.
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
