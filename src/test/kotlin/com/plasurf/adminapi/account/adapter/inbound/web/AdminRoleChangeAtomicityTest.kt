package com.plasurf.adminapi.account.adapter.inbound.web

import com.plasurf.adminapi.audit.application.port.inbound.RecordAuditEventCommand
import com.plasurf.adminapi.audit.application.port.inbound.RecordAuditEventUseCase
import com.plasurf.adminapi.audit.application.service.AuditEventService
import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.support.AdminFixtures
import com.plasurf.adminapi.support.PostgresTestDatabase
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.http.HttpHeaders
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.reactive.server.WebTestClient
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

// 역할 변경과 감사 이벤트는 같은 트랜잭션이다. 감사 기록이 실패하면 역할 변경도 남지 않아야 한다 (REVIEW.md R-05).
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(AdminRoleChangeAtomicityTest.FailingAuditConfig::class)
class AdminRoleChangeAtomicityTest {
    @LocalServerPort
    private var port: Int = 0

    @Autowired
    private lateinit var database: R2dbcDatabase

    private val fixtures by lazy { AdminFixtures(database) }

    @TestConfiguration
    class FailingAuditConfig {
        /** [failFor]에 든 대상의 감사 기록만 실패시키고 나머지는 실제 기록에 맡긴다. */
        @Bean
        @Primary
        fun failingAudit(real: AuditEventService): RecordAuditEventUseCase =
            object : RecordAuditEventUseCase {
                override suspend fun record(command: RecordAuditEventCommand): UUID {
                    val id = real.record(command)
                    check(command.target.id !in failFor) { "테스트가 일부러 실패시킨 감사 기록" }
                    return id
                }
            }
    }

    @Test
    @DisplayName("감사 기록이 실패하면 역할 부여·해제와 초대 링크 폐기가 모두 롤백되고 감사 이벤트도 남지 않는다")
    fun auditFailureRollsBackRoleChange() {
        val actor = runBlocking { fixtures.createAdmin(activeRoles = setOf(AdminRole.SUPERADMIN)) }
        val now = Instant.now().truncatedTo(ChronoUnit.MICROS)
        val token =
            runBlocking { fixtures.createSession(actor.id, now, now.plus(Duration.ofMinutes(30)), now.plus(Duration.ofHours(8))).token }
        val bare = runBlocking { fixtures.createAdmin(activeRoles = emptySet()) }
        val holder = runBlocking { fixtures.createAdmin(activeRoles = setOf(AdminRole.SUPERADMIN)) }
        val invitee = runBlocking { fixtures.createAdmin(activeRoles = emptySet()) }
        val link = runBlocking { fixtures.createInvitationLink(invitee.id, now, now, now.plus(Duration.ofHours(24)), holder.id) }
        failFor += setOf(bare.id, holder.id)

        listOf("PUT" to bare.id, "DELETE" to holder.id).forEach { (method, target) ->
            WebTestClient
                .bindToServer()
                .baseUrl("http://localhost:$port")
                .build()
                .method(
                    org.springframework.http.HttpMethod
                        .valueOf(method),
                ).uri("/api/v1/admins/$target/roles/SUPERADMIN")
                .cookie("plasurf_admin_session", token)
                .header(HttpHeaders.ORIGIN, "https://admin.plasurf.com")
                .exchange()
                .expectStatus()
                .is5xxServerError
        }

        assertThat(runBlocking { fixtures.roleAssignmentsOf(bare.id) }).isEmpty()
        assertThat(runBlocking { fixtures.roleAssignmentsOf(holder.id) }.single().revokedAt).isNull()
        assertThat(runBlocking { fixtures.tokenRevokedAt(link) }).isNull()
        assertThat(runBlocking { fixtures.auditEventsFor(bare.id) + fixtures.auditEventsFor(holder.id) }).isEmpty()
    }

    companion object {
        private val failFor: MutableSet<UUID> = ConcurrentHashMap.newKeySet()

        @JvmStatic
        @DynamicPropertySource
        fun database(registry: DynamicPropertyRegistry) = PostgresTestDatabase.registerR2dbc(registry)
    }
}
