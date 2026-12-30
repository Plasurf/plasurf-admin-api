package com.plasurf.adminapi.shared.mail

import com.plasurf.adminapi.support.RecordingMailMetrics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.slf4j.MDCContext
import kotlinx.coroutines.withTimeoutOrNull
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.slf4j.MDC
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.time.measureTimedValue

// 발송 대기 제한. 근거: plasurf-docs design/authentication.md "이메일 확인과 발송" 2·3, "초대 메일 접수 확인"
class TimeLimitedMailSenderTest {
    private val message = MailMessage(MailPurpose.INVITATION, "user@example.com", "제목", "본문")
    private val metrics = RecordingMailMetrics()

    @Test
    @DisplayName("발송기의 결과를 그대로 돌려주고 한 번씩 센다")
    fun passesThroughStatus() {
        MailDeliveryStatus.entries.forEach { expected ->
            val status = runBlocking { TimeLimitedMailSender({ expected }, Duration.ofSeconds(1), metrics).send(message) }
            assertThat(status).isEqualTo(expected)
        }
        assertThat(metrics.counted).containsExactlyElementsOf(MailDeliveryStatus.entries.map { "sent INVITATION $it" })
    }

    @Test
    @DisplayName("발송기가 예외를 던지면 실패다")
    fun exceptionIsFailed() {
        val status = runBlocking { TimeLimitedMailSender({ error("연결 실패") }, Duration.ofSeconds(1), metrics).send(message) }

        assertThat(status).isEqualTo(MailDeliveryStatus.FAILED)
        assertThat(metrics.counted).containsExactly("sent INVITATION FAILED")
    }

    @Test
    @DisplayName("발송기를 고르지 않았으면 메일 없이 성공하지 않고 실패다")
    fun missingTransportIsFailed() {
        val status = runBlocking { TimeLimitedMailSender(null, Duration.ofSeconds(1), metrics).send(message) }

        assertThat(status).isEqualTo(MailDeliveryStatus.FAILED)
        assertThat(metrics.counted).containsExactly("sent INVITATION FAILED")
    }

    // plasurf-docs infrastructure/operations.md "로그". 발송기가 남기는 로그도 어느 요청의 것인지 알 수 있어야 한다.
    @Test
    @DisplayName("발송 스레드의 로그에도 요청의 로그 값이 붙는다")
    fun transportThreadKeepsLogFields() {
        var seen: String? = null
        val transport =
            MailTransport {
                seen = MDC.get("requestId")
                MailDeliveryStatus.ACCEPTED
            }

        runBlocking(
            MDCContext(mapOf("requestId" to "r-1")),
        ) { TimeLimitedMailSender(transport, Duration.ofSeconds(1), metrics).send(message) }

        assertThat(seen).isEqualTo("r-1")
    }

    // 소켓 읽기처럼 인터럽트로 풀리지 않는 대기도 끝까지 기다리지 않아야 제한 시간이 지켜진다.
    @Test
    @DisplayName("인터럽트를 무시하고 오래 걸리는 발송기도 제한 시간에 끊고 접수 미확인이다")
    fun timesOutEvenIfTransportIgnoresInterrupt() {
        val release = CountDownLatch(1)
        val stuck =
            MailTransport {
                while (!release.await(10, TimeUnit.SECONDS)) {
                    // 인터럽트가 와도 계속 기다린다.
                }
                MailDeliveryStatus.ACCEPTED
            }
        val uninterruptible =
            MailTransport {
                var interrupted = false
                while (true) {
                    try {
                        if (release.await(10, TimeUnit.SECONDS)) break
                    } catch (e: InterruptedException) {
                        interrupted = true
                    }
                }
                if (interrupted) Thread.currentThread().interrupt()
                MailDeliveryStatus.ACCEPTED
            }

        try {
            listOf(stuck, uninterruptible).forEach { transport ->
                val (status, took) =
                    measureTimedValue {
                        runBlocking {
                            TimeLimitedMailSender(
                                transport,
                                Duration.ofMillis(300),
                                metrics,
                            ).send(message)
                        }
                    }
                assertThat(status).isEqualTo(MailDeliveryStatus.UNKNOWN)
                assertThat(took.inWholeMilliseconds).isLessThan(2_000)
            }
            assertThat(metrics.counted).hasSize(2).containsOnly("sent INVITATION UNKNOWN")
        } finally {
            release.countDown()
        }
    }

    // 초대 메일은 시도 저장부터 5초라, 부르는 쪽이 남은 시간만큼 더 짧게 기다린다.
    @Test
    @DisplayName("부르는 쪽이 더 짧게 기다리면 그때 돌아오고 발송 스레드에 인터럽트를 걸며, 접수 미확인으로 한 번 센다")
    fun callerCanWaitLess() {
        val interrupted = CountDownLatch(1)
        val transport =
            MailTransport {
                try {
                    Thread.sleep(30_000)
                } catch (e: InterruptedException) {
                    interrupted.countDown()
                }
                MailDeliveryStatus.ACCEPTED
            }

        val (status, took) =
            measureTimedValue {
                runBlocking { withTimeoutOrNull(300) { TimeLimitedMailSender(transport, Duration.ofSeconds(30), metrics).send(message) } }
            }

        assertThat(status).isNull()
        assertThat(took.inWholeMilliseconds).isLessThan(10_000)
        assertThat(interrupted.await(10, TimeUnit.SECONDS)).isTrue()
        assertThat(metrics.counted).containsExactly("sent INVITATION UNKNOWN")
    }

    // 기다리는 동안 스레드를 막으면 공용 I/O 스레드 풀(기본 64개)이 차서, 동시 발송이 많을 때 뒤의 요청이 제한 시간보다 늦게 끝난다.
    @Test
    @DisplayName("기다리는 동안 스레드를 차지하지 않아 발송 300건이 동시에 걸려도 모두 제한 시간 무렵에 끝난다")
    fun waitingDoesNotHoldThreads() {
        val release = CountDownLatch(1)
        val sender = TimeLimitedMailSender({ release.await().let { MailDeliveryStatus.ACCEPTED } }, Duration.ofMillis(500), metrics)

        try {
            val (statuses, took) =
                measureTimedValue {
                    runBlocking(Dispatchers.Default) { List(300) { async { sender.send(message) } }.awaitAll() }
                }

            assertThat(statuses).containsOnly(MailDeliveryStatus.UNKNOWN)
            assertThat(took.inWholeMilliseconds).isLessThan(1_500)
        } finally {
            release.countDown()
        }
    }
}
