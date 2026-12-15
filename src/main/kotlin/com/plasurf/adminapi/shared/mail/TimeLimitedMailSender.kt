package com.plasurf.adminapi.shared.mail

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import org.slf4j.LoggerFactory
import java.time.Duration
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * 발송기를 제한 시간 안에서만 기다린다. 시간이 지나면 기다리기를 그만두고 접수 미확인으로 본다.
 *
 * 근거: plasurf-docs design/authentication.md "이메일 확인과 발송" 2·3
 * CONTRACT-GAP(#44): 기다리는 시간이 계약에 없어 회원 API(plasurf-api)와 같은 5초로 둔다.
 *
 * 시간 제한을 발송기 구현마다 맡기면 구현 하나가 빠뜨렸을 때 요청이 끝없이 걸린다. 여기 한 곳에서 지킨다.
 * 발송은 가상 스레드에서 돌리고, 시간이 지나면 그 스레드를 기다리지 않고 버린다(인터럽트만 건다). 스레드를 막는 소켓 읽기는
 * 인터럽트로 풀리지 않아 끝까지 기다리면 제한 시간을 넘길 수 있기 때문이다. 버린 발송은 SMTP 소켓 시간 제한에서 끝난다.
 *
 * @param transport 고른 발송기. `null`이면 `plasurf.mail.sender`를 정하지 않은 설정이라 늘 실패로 답한다(메일 없이 성공하지 않게).
 */
class TimeLimitedMailSender(
    private val transport: MailTransport?,
    private val timeout: Duration,
) : SendMailPort {
    override suspend fun send(message: MailMessage): MailDeliveryStatus {
        if (transport == null) {
            log.error("메일 발송기가 없어 보내지 못했다. plasurf.mail.sender를 확인한다.")
            return MailDeliveryStatus.FAILED
        }
        val task = FutureTask { transport.send(message) }
        Thread.ofVirtual().name("mail-send").start(task)
        return try {
            runInterruptible(Dispatchers.IO) { task.get(timeout.toMillis(), TimeUnit.MILLISECONDS) }
        } catch (e: TimeoutException) {
            task.cancel(true)
            log.warn("메일 발송 접수를 제한 시간 안에 확인하지 못했다: timeout={}", timeout)
            MailDeliveryStatus.UNKNOWN
        } catch (e: ExecutionException) {
            // 예외 메시지에 받는 주소가 들어 있을 수 있어 종류만 남긴다.
            log.warn("메일 발송이 실패했다: cause={}", e.cause?.javaClass?.name)
            MailDeliveryStatus.FAILED
        } catch (e: InterruptedException) {
            task.cancel(true)
            throw e
        }
    }

    private companion object {
        val log = LoggerFactory.getLogger(TimeLimitedMailSender::class.java)
    }
}
