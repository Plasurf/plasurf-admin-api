package com.plasurf.adminapi.shared.mail

/**
 * 업무 도메인이 메일을 보낼 때 쓰는 포트. 구현은 [TimeLimitedMailSender]다.
 *
 * - 예외를 던지지 않고 늘 결과를 돌려준다.
 * - 제한 시간(`plasurf.mail.send-timeout`) 안에 돌아온다. 그래서 트랜잭션 밖에서 불러야 한다
 *   (plasurf-docs design/authentication.md "이메일 확인과 발송" 2 "발송 응답은 트랜잭션 밖에서 제한 시간을 두고 기다린다").
 */
interface SendMailPort {
    suspend fun send(message: MailMessage): MailDeliveryStatus
}

/**
 * 메일을 실제 발송 서비스에 넘기는 구현(SMTP, 운영 발송 서비스, 메모리). 접수를 기다리며 스레드를 막아도 된다.
 * 제한 시간은 [TimeLimitedMailSender]가 지키므로 구현마다 따로 두지 않아도 된다.
 *
 * 받지 않은 것이 확실하면 예외를 던진다. 예외는 [MailDeliveryStatus.FAILED]로 기록된다.
 */
fun interface MailTransport {
    fun send(message: MailMessage): MailDeliveryStatus
}
