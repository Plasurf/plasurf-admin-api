package com.plasurf.adminapi.shared.mail

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.completeWith
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import java.time.Duration
import kotlin.time.toKotlinDuration

/**
 * 발송기를 제한 시간 안에서만 기다린다. 시간이 지나면 기다리기를 그만두고 접수 미확인으로 본다.
 *
 * 근거: plasurf-docs design/authentication.md "이메일 확인과 발송" 2·3, "초대 메일 접수 확인"(5초)
 *
 * 시간 제한을 발송기 구현마다 맡기면 구현 하나가 빠뜨렸을 때 요청이 끝없이 걸린다. 여기 한 곳에서 지킨다.
 *
 * - 발송은 스레드를 막는 I/O라 가상 스레드에서 돌린다. 코루틴 안(`withContext(Dispatchers.IO)`, `runInterruptible`)에서
 *   돌리면 구조적 동시성 때문에 시간이 지나도 발송이 실제로 끝날 때까지 기다린다. 소켓 읽기는 인터럽트로 풀리지 않아 SMTP
 *   소켓 시간 제한(단계마다 5초)까지 늘어난다.
 * - 기다리기는 일시 중단(`await`)이라 기다리는 동안 스레드를 차지하지 않는다.
 * - 시간이 지나면 발송 스레드를 기다리지 않고 버린다(인터럽트만 건다). 버린 발송은 SMTP 소켓 시간 제한에서 끝난다.
 *   가상 스레드라 버린 발송이 쌓여도 공용 스레드 풀을 차지하지 않는다.
 *
 * @param transport 고른 발송기. `null`이면 `plasurf.mail.sender`를 정하지 않은 설정이라 늘 실패로 답한다(메일 없이 성공하지 않게).
 * @param metrics 발송마다 결과를 한 번 센다
 */
class TimeLimitedMailSender(
    private val transport: MailTransport?,
    private val timeout: Duration,
    private val metrics: MailMetricsPort,
) : SendMailPort {
    override suspend fun send(message: MailMessage): MailDeliveryStatus {
        val status =
            try {
                deliver(message)
            } catch (e: CancellationException) {
                // 부르는 쪽이 먼저 그만 기다린 경우다(초대 메일의 접수 시한). 받았는지 모르므로 접수 미확인으로 센다.
                metrics.sent(message.purpose, MailDeliveryStatus.UNKNOWN)
                throw e
            }
        metrics.sent(message.purpose, status)
        return status
    }

    private suspend fun deliver(message: MailMessage): MailDeliveryStatus {
        val transport =
            transport ?: run {
                log.error("메일 발송기가 없어 보내지 못했다. plasurf.mail.sender를 확인한다.")
                return MailDeliveryStatus.FAILED
            }
        val outcome = CompletableDeferred<MailDeliveryStatus>()
        // 새 스레드는 로그 값(요청 ID)을 물려받지 않아 옮겨 준다.
        val logFields = MDC.getCopyOfContextMap()
        val sender =
            Thread.ofVirtual().name("mail-send").start {
                logFields?.let(MDC::setContextMap)
                outcome.completeWith(runCatching { transport.send(message) })
            }
        return try {
            withTimeoutOrNull(timeout.toKotlinDuration()) { outcome.await() }
                ?: MailDeliveryStatus.UNKNOWN.also {
                    sender.interrupt()
                    log.warn("메일 발송 접수를 제한 시간 안에 확인하지 못했다: timeout={}", timeout)
                }
        } catch (e: CancellationException) {
            // 요청이 취소됐다. 발송도 그만두게 하고 취소를 그대로 올린다.
            sender.interrupt()
            throw e
        } catch (e: Exception) {
            // 예외 메시지에 받는 주소가 들어 있을 수 있어 종류만 남긴다.
            log.warn("메일 발송이 실패했다: cause={}", e.javaClass.name)
            MailDeliveryStatus.FAILED
        }
    }

    private companion object {
        val log = LoggerFactory.getLogger(TimeLimitedMailSender::class.java)
    }
}
