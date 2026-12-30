package com.plasurf.adminapi.auth.application.service

import com.plasurf.adminapi.auth.application.port.outbound.PasswordResetLinkPort
import com.plasurf.adminapi.auth.application.port.outbound.PasswordResetMailPort
import com.plasurf.adminapi.auth.application.port.outbound.PasswordResetTarget
import com.plasurf.adminapi.auth.domain.PasswordResetLinkState
import com.plasurf.adminapi.shared.mail.MailDeliveryStatus
import com.plasurf.adminapi.shared.persistence.TransactionPort
import com.plasurf.adminapi.shared.token.OneTimeToken
import com.plasurf.adminapi.support.LogEvents
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.slf4j.MDC
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue

// plasurf-docs design/authentication.md "관리자 비밀번호 재설정". close()가 하던 발송을 기다리므로 닫은 뒤 결과를 본다.
@ExtendWith(OutputCaptureExtension::class)
class AdminPasswordResetMailerTest {
    private val now = Instant.parse("2026-12-25T03:00:00Z")
    private val target = PasswordResetTarget(UUID.randomUUID(), "Admin@example.com")
    private val links = FakeLinks()
    private val mail = FakeMail()
    private val transactions = TrackingTransactions()
    private val mailer = AdminPasswordResetMailer(links, mail, transactions, Clock.fixed(now, ZoneOffset.UTC))

    @Test
    @DisplayName("ACTIVE 계정이면 30분짜리 링크를 저장하고, 커밋한 뒤 등록 이메일로 그 토큰을 보낸다. 종료는 하던 발송을 기다린다")
    fun issuesThenSends() {
        links.target = target
        mail.takes = 300

        mailer.enqueue("admin@example.com")
        mailer.close()

        val (adminId, hash, validity) = links.issued.single()
        val (email, token) = mail.sent.single()
        assertThat(adminId).isEqualTo(target.adminId)
        assertThat(validity).isEqualTo(now to now.plus(Duration.ofMinutes(30)))
        assertThat(email).isEqualTo("Admin@example.com")
        assertThat(OneTimeToken.hashOf(token)).isEqualTo(hash)
        assertThat(mail.sentInsideTransaction).isFalse()
    }

    @Test
    @DisplayName("ACTIVE 계정이 없으면 링크도 메일도 만들지 않는다")
    fun ignoresUnknownAccount() {
        mailer.enqueue("nobody@example.com")
        mailer.close()

        assertThat(transactions.count).isEqualTo(1)
        assertThat(links.issued).isEmpty()
        assertThat(mail.sent).isEmpty()
    }

    @Test
    @DisplayName("접수 미확인·예외·새어 나온 취소·Error는 로그에 남기되 이메일과 토큰은 찍지 않고, 다음 발송을 막지 않는다")
    fun logsFailureWithoutSecrets(output: CapturedOutput) {
        links.target = target
        mail.results += { MailDeliveryStatus.UNKNOWN }
        mail.results += { error("rejected ${target.email}") }
        mail.results += { throw CancellationException("의존하는 쪽에서 새어 나온 취소") }
        mail.results += { throw NoClassDefFoundError("Missing") }

        repeat(5) { mailer.enqueue("admin@example.com") }
        mailer.close()

        assertThat(mail.sent).hasSize(5)
        assertThat(output.all).contains(target.adminId.toString(), "UNKNOWN", "IllegalStateException")
        assertThat(output.all.lowercase()).doesNotContain("admin@example.com")
        mail.sent.forEach { (_, token) -> assertThat(output.all).doesNotContain(token) }
    }

    // plasurf-docs infrastructure/operations.md "로그"
    @Test
    @DisplayName("응답한 뒤에 남기는 로그에도 그 메일을 요청한 요청의 ID가 붙고, 다음 메일로 넘어가지 않는다")
    fun logsWithTheRequestThatAsked() {
        links.target = target
        repeat(3) { mail.results += { MailDeliveryStatus.UNKNOWN } }

        LogEvents(AdminPasswordResetMailer::class.java.name).use { logs ->
            listOf("r-1", "r-2").forEach { requestId ->
                MDC.putCloseable("requestId", requestId).use { mailer.enqueue("admin@example.com") }
            }
            mailer.enqueue("admin@example.com")
            mailer.close()

            assertThat(logs.all.map { it.mdcPropertyMap["requestId"] }).containsExactly("r-1", "r-2", null)
        }
    }

    @Test
    @DisplayName("같은 이메일은 앞선 메일의 발송이 끝난 뒤 다음 링크를 발급해, 발급한 순서대로 보낸다")
    fun keepsOrderPerEmail() {
        links.target = target
        var issuedWhileSendingFirst = 0
        mail.results += {
            issuedWhileSendingFirst = links.issued.size
            MailDeliveryStatus.ACCEPTED
        }
        mail.takes = 300

        repeat(2) { mailer.enqueue("admin@example.com") }
        mailer.close()

        assertThat(issuedWhileSendingFirst).isEqualTo(1)
        assertThat(mail.sent.map { (_, token) -> OneTimeToken.hashOf(token).toList() })
            .isEqualTo(links.issued.map { it.second.toList() })
            .hasSize(2)
    }

    @Test
    @DisplayName("대기열이 차면 계정을 조회하지 않고 버리며, 버린 수는 요청이 아니라 작업자가 이메일 없이 로그에 남긴다")
    fun dropsWhenQueueIsFull(output: CapturedOutput) {
        val gate = CompletableDeferred<Unit>()
        links.gate = gate
        mailer.enqueue("admin@example.com")
        // 첫 요청이 대기열에서 나와 처리 중이 될 때까지 기다린다.
        runBlocking { withTimeout(5_000) { while (transactions.count == 0) delay(10) } }

        repeat(55) { mailer.enqueue("admin@example.com") }
        assertThat(output.all).doesNotContain("대기열이 차서")
        gate.complete(Unit)
        mailer.close()

        assertThat(transactions.count).isEqualTo(1 + 50)
        assertThat(output.all.lines().filter { "대기열이 차서" in it }).singleElement().asString().contains("count=5")
        assertThat(output.all).doesNotContain("admin@example.com")
    }

    private inner class FakeLinks : PasswordResetLinkPort {
        @Volatile
        var target: PasswordResetTarget? = null
        val issued = ConcurrentLinkedQueue<Triple<UUID, ByteArray, Pair<Instant, Instant>>>()

        @Volatile
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun lockActiveAccount(email: String): PasswordResetTarget? {
            gate?.await()
            return target
        }

        override suspend fun issue(
            adminId: UUID,
            tokenHash: ByteArray,
            issuedAt: Instant,
            expiresAt: Instant,
        ) {
            issued += Triple(adminId, tokenHash, issuedAt to expiresAt)
        }

        override suspend fun find(tokenHash: ByteArray): PasswordResetLinkState? = error("발송은 링크를 찾지 않는다")

        override suspend fun reset(
            adminId: UUID,
            tokenId: UUID,
            passwordHash: String,
            at: Instant,
        ): Int = error("발송은 비밀번호를 바꾸지 않는다")
    }

    private inner class FakeMail : PasswordResetMailPort {
        val sent = ConcurrentLinkedQueue<Pair<String, String>>()
        val results = ConcurrentLinkedQueue<() -> MailDeliveryStatus>()

        @Volatile
        var takes = 0L

        @Volatile
        var sentInsideTransaction = false

        override suspend fun send(
            email: String,
            token: String,
        ): MailDeliveryStatus {
            if (transactions.open > 0) sentInsideTransaction = true
            delay(takes)
            sent += email to token
            return results.poll()?.invoke() ?: MailDeliveryStatus.ACCEPTED
        }
    }

    private class TrackingTransactions : TransactionPort {
        @Volatile
        var open = 0

        @Volatile
        var count = 0

        override suspend fun <T> inTransaction(block: suspend () -> T): T {
            count++
            open++
            return try {
                block()
            } finally {
                open--
            }
        }
    }
}
