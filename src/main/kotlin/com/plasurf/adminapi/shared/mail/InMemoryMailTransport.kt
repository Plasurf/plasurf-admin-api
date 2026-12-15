package com.plasurf.adminapi.shared.mail

import java.util.concurrent.ConcurrentLinkedQueue

/**
 * 보내지 않고 메모리에만 두는 발송기. 테스트(`plasurf.mail.sender=memory`)에서 받은 메일의 링크를 꺼내 다음 단계를 잇는다.
 * 운영에서는 고르지 않는다. 늘 접수로 답하므로 실제로 메일이 나가지 않아도 링크가 활성화된다.
 */
class InMemoryMailTransport : MailTransport {
    private val sent = ConcurrentLinkedQueue<MailMessage>()

    override fun send(message: MailMessage): MailDeliveryStatus {
        sent += message
        return MailDeliveryStatus.ACCEPTED
    }

    /** 지금까지 받은 메일 중 [to]에게 간 것. 테스트끼리 같은 발송기를 쓰므로 받는 주소로 고른다. */
    fun sentTo(to: String): List<MailMessage> = sent.filter { it.to == to }
}
