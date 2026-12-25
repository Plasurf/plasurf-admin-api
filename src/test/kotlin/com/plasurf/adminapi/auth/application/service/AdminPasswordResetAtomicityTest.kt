package com.plasurf.adminapi.auth.application.service

import com.plasurf.adminapi.audit.application.port.inbound.RecordAuditEventCommand
import com.plasurf.adminapi.audit.application.port.inbound.RecordAuditEventUseCase
import com.plasurf.adminapi.audit.application.service.AuditEventService
import com.plasurf.adminapi.auth.application.port.inbound.ResetAdminPasswordCommand
import com.plasurf.adminapi.auth.application.port.inbound.ResetAdminPasswordUseCase
import com.plasurf.adminapi.auth.application.port.outbound.LoginThrottleKeyPort
import com.plasurf.adminapi.auth.application.port.outbound.LoginThrottlePort
import com.plasurf.adminapi.auth.domain.SourceAddress
import com.plasurf.adminapi.support.AdminFixtures
import com.plasurf.adminapi.support.InvitationFixtures
import com.plasurf.adminapi.support.PasswordResetFixtures
import com.plasurf.adminapi.support.PostgresTestDatabase
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.jetbrains.exposed.v1.r2dbc.transactions.suspendTransaction
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

// 비밀번호 저장·링크 소비·세션 폐기·로그인 제한 초기화·감사 이벤트는 같은 트랜잭션이다 (plasurf-docs design/authentication.md "관리자 비밀번호 재설정", REVIEW.md R-05).
@SpringBootTest
@Import(AdminPasswordResetAtomicityTest.FailingAuditConfig::class)
class AdminPasswordResetAtomicityTest {
    @Autowired
    private lateinit var database: R2dbcDatabase

    @Autowired
    private lateinit var resetPassword: ResetAdminPasswordUseCase

    @Autowired
    private lateinit var throttleKeys: LoginThrottleKeyPort

    @Autowired
    private lateinit var throttle: LoginThrottlePort

    private val fixtures by lazy { AdminFixtures(database) }

    @TestConfiguration
    class FailingAuditConfig {
        /** 실제로 기록한 뒤 실패시킨다. */
        @Bean
        @Primary
        fun failingAudit(real: AuditEventService): RecordAuditEventUseCase =
            object : RecordAuditEventUseCase {
                override suspend fun record(command: RecordAuditEventCommand): UUID {
                    real.record(command)
                    error(AUDIT_FAILURE)
                }
            }
    }

    @Test
    @DisplayName("감사 기록이 실패하면 비밀번호·링크 소비·세션 폐기·로그인 제한 초기화가 모두 롤백되고 감사 이벤트도 남지 않는다")
    fun auditFailureRollsBackReset() {
        val resets = PasswordResetFixtures(database)
        val admin = runBlocking { fixtures.createAdmin() }
        fixtures.sessionOf(admin.id)
        val link = runBlocking { resets.createLink(admin.id) }
        val keys = throttleKeys.keysOf(admin.email, SourceAddress.resolve(emptyList(), "203.0.113.7"))
        runBlocking { suspendTransaction(db = database) { throttle.recordFailure(keys, Instant.now().truncatedTo(ChronoUnit.MICROS)) } }

        val failure =
            runBlocking { runCatching { resetPassword.reset(ResetAdminPasswordCommand(link.token, "violet kettle orbits quietly")) } }

        assertThat(failure.exceptionOrNull()).hasMessage(AUDIT_FAILURE)
        val account = runBlocking { InvitationFixtures(database).accountByEmail(admin.email) }!!
        assertThat(account.passwordHash).isEqualTo("fixture-not-a-hash")
        assertThat(runBlocking { resets.linksOf(admin.id) }.single().consumedAt).isNull()
        assertThat(
            runBlocking { fixtures.sessionsOf(admin.id) }
                .single()
                .second.revokedAt,
        ).isNull()
        assertThat(runBlocking { fixtures.throttleRows(keys.account) }).hasSize(1)
        assertThat(runBlocking { fixtures.auditEventsFor(admin.id) }).isEmpty()
    }

    companion object {
        private const val AUDIT_FAILURE = "테스트가 일부러 실패시킨 감사 기록"

        @JvmStatic
        @DynamicPropertySource
        fun database(registry: DynamicPropertyRegistry) = PostgresTestDatabase.registerR2dbc(registry)
    }
}
