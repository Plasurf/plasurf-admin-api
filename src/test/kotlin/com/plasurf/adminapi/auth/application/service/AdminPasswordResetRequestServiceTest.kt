package com.plasurf.adminapi.auth.application.service

import com.plasurf.adminapi.auth.application.port.inbound.RequestAdminPasswordResetCommand
import com.plasurf.adminapi.auth.application.port.outbound.PasswordResetLinkPort
import com.plasurf.adminapi.auth.application.port.outbound.PasswordResetMailPort
import com.plasurf.adminapi.auth.application.port.outbound.PasswordResetRequestKeyPort
import com.plasurf.adminapi.auth.application.port.outbound.PasswordResetRequestLogPort
import com.plasurf.adminapi.auth.application.port.outbound.PasswordResetTarget
import com.plasurf.adminapi.auth.domain.PasswordResetLinkState
import com.plasurf.adminapi.auth.domain.PasswordResetRateLimitedException
import com.plasurf.adminapi.auth.domain.PasswordResetRequestKeys
import com.plasurf.adminapi.auth.domain.PasswordResetRequestScope
import com.plasurf.adminapi.auth.domain.SourceAddress
import com.plasurf.adminapi.shared.mail.MailDeliveryStatus
import com.plasurf.adminapi.shared.persistence.TransactionPort
import com.plasurf.adminapi.support.RecordingMailMetrics
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue

// 요청 한도와 발송 접수의 관계. plasurf-docs design/authentication.md "비밀번호 재설정 요청 한도"
class AdminPasswordResetRequestServiceTest {
    private val clock = Clock.fixed(Instant.parse("2026-12-25T03:00:00Z"), ZoneOffset.UTC)
    private val transactions =
        object : TransactionPort {
            override suspend fun <T> inTransaction(block: suspend () -> T): T = block()
        }
    private val links = FakeLinks()
    private val metrics = RecordingMailMetrics()
    private val mailer =
        AdminPasswordResetMailer(
            links,
            object : PasswordResetMailPort {
                override suspend fun send(
                    email: String,
                    token: String,
                ): MailDeliveryStatus = error("없는 계정에는 보내지 않는다")
            },
            transactions,
            clock,
        )
    private val service =
        AdminPasswordResetRequestService(
            object : PasswordResetRequestKeyPort {
                override fun keysOf(
                    email: String,
                    source: SourceAddress,
                ) = PasswordResetRequestKeys(source = source.value.toByteArray(), email = email.toByteArray())
            },
            FakeLog(),
            mailer,
            metrics,
            transactions,
            clock,
        )

    @Test
    @DisplayName("이메일 한도를 넘은 요청은 오류 없이 끝나지만 발송을 맡기지 않고, 한도로 보내지 않은 것으로 센다")
    fun skipsMailOverEmailLimit() =
        runTest {
            (1..3).forEach { service.request(commandFrom("203.0.113.$it")) }
            assertThat(metrics.counted).isEmpty()
            service.request(commandFrom("203.0.113.4"))

            // 종료는 대기열에 든 작업을 모두 처리한 뒤 끝나므로, 잘못 맡긴 작업이 있으면 여기서 드러난다.
            mailer.close()
            assertThat(links.lookedUp).hasSize(3)
            assertThat(metrics.counted).containsExactly("rateLimited PASSWORD_RESET")
        }

    @Test
    @DisplayName("출처 한도를 넘어 거절한 요청도 한도로 보내지 않은 것으로 한 번 센다")
    fun countsSourceLimit() =
        runTest {
            val limit = PasswordResetRequestScope.SOURCE.limit
            repeat(limit) { service.request(commandFrom("203.0.113.1", "admin$it@example.com")) }
            assertThat(metrics.counted).isEmpty()

            val failure = runCatching { service.request(commandFrom("203.0.113.1", "other@example.com")) }.exceptionOrNull()

            assertThat(failure).isInstanceOf(PasswordResetRateLimitedException::class.java)
            assertThat(metrics.counted).containsExactly("rateLimited PASSWORD_RESET")
            mailer.close()
        }

    private fun commandFrom(
        ip: String,
        email: String = "admin@example.com",
    ) = RequestAdminPasswordResetCommand(email, SourceAddress.resolve(emptyList(), ip))

    private class FakeLog : PasswordResetRequestLogPort {
        private val recorded = mutableListOf<Triple<PasswordResetRequestScope, String, Instant>>()

        override suspend fun lock(
            scope: PasswordResetRequestScope,
            key: ByteArray,
        ) = Unit

        override suspend fun countedAt(
            scope: PasswordResetRequestScope,
            key: ByteArray,
            now: Instant,
        ): List<Instant> = recorded.filter { it.first == scope && it.second == String(key) }.map { it.third }

        override suspend fun record(
            scope: PasswordResetRequestScope,
            key: ByteArray,
            now: Instant,
        ) {
            recorded += Triple(scope, String(key), now)
        }
    }

    private class FakeLinks : PasswordResetLinkPort {
        val lookedUp = ConcurrentLinkedQueue<String>()

        override suspend fun lockActiveAccount(email: String): PasswordResetTarget? {
            lookedUp += email
            return null
        }

        override suspend fun issue(
            adminId: UUID,
            tokenHash: ByteArray,
            issuedAt: Instant,
            expiresAt: Instant,
        ) = error("없는 계정에는 발급하지 않는다")

        override suspend fun find(tokenHash: ByteArray): PasswordResetLinkState? = error("요청은 링크를 찾지 않는다")

        override suspend fun reset(
            adminId: UUID,
            tokenId: UUID,
            passwordHash: String,
            at: Instant,
        ): Int = error("요청은 비밀번호를 바꾸지 않는다")
    }
}
