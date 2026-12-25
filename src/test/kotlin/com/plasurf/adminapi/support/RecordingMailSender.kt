package com.plasurf.adminapi.support

import com.plasurf.adminapi.shared.mail.MailDeliveryStatus
import com.plasurf.adminapi.shared.mail.MailMessage
import com.plasurf.adminapi.shared.mail.SendMailPort
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * 테스트용 메일 발송기. 보내지 않고 받은 메일을 모아 두고, 받는 주소마다 결과와 발송 중에 할 일을 정할 수 있다.
 * 운영 코드에는 메일 없이 접수로 답하는 발송기를 두지 않으므로(PR #46) 테스트 소스에만 있다.
 * 테스트끼리 같은 빈을 쓰므로 받는 주소(테스트마다 고유)로 나눈다.
 */
class RecordingMailSender : SendMailPort {
    private val sent = ConcurrentLinkedQueue<MailMessage>()
    private val results = ConcurrentHashMap<String, ArrayDeque<MailDeliveryStatus>>()
    private val hooks = ConcurrentHashMap<String, ArrayDeque<suspend () -> Unit>>()

    override suspend fun send(message: MailMessage): MailDeliveryStatus {
        sent += message
        synchronized(hooks) { hooks[message.to]?.removeFirstOrNull() }?.invoke()
        return synchronized(results) { results[message.to]?.removeFirstOrNull() } ?: MailDeliveryStatus.ACCEPTED
    }

    /** [to]에게 보내는 다음 메일의 결과. 여러 번 부르면 순서대로 쓴다. 정하지 않으면 접수다. */
    fun nextResult(
        to: String,
        status: MailDeliveryStatus,
    ) {
        synchronized(results) { results.getOrPut(to) { ArrayDeque() }.addLast(status) }
    }

    /** [to]에게 보내는 다음 메일을 발송하는 동안(트랜잭션 밖) 한 번 할 일. */
    fun duringNextSend(
        to: String,
        action: suspend () -> Unit,
    ) {
        synchronized(hooks) { hooks.getOrPut(to) { ArrayDeque() }.addLast(action) }
    }

    fun sentTo(to: String): List<MailMessage> = sent.filter { it.to == to }

    /** 메일 본문의 초대 링크 토큰. */
    fun tokenSentTo(to: String): String = Regex("""/invitation\?token=([A-Za-z0-9_-]+)""").find(sentTo(to).last().text)!!.groupValues[1]

    /** 비밀번호 재설정 메일 본문의 링크 토큰. */
    fun resetTokenIn(message: MailMessage): String =
        Regex("""https://admin\.plasurf\.com/password-reset/confirm#token=([A-Za-z0-9_-]+)""").find(message.text)!!.groupValues[1]

    @TestConfiguration
    class Config {
        @Bean
        @Primary
        fun recordingMailSender() = RecordingMailSender()
    }
}
