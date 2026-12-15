package com.plasurf.adminapi.config

import com.plasurf.adminapi.shared.mail.InMemoryMailTransport
import com.plasurf.adminapi.shared.mail.MailTransport
import com.plasurf.adminapi.shared.mail.SendMailPort
import com.plasurf.adminapi.shared.mail.TimeLimitedMailSender
import com.plasurf.adminapi.shared.mail.smtp.SmtpMailTransport
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.mail.javamail.JavaMailSenderImpl
import java.time.Clock
import java.time.Duration

/**
 * 메일 발송기 고르기. `plasurf.mail.sender`가 `smtp`면 `spring.mail` 서버(로컬 Mailpit)로 보내고, `memory`면 보내지 않고
 * 메모리에 둔다(테스트). 비어 있으면 앱은 뜨고 발송은 늘 실패로 기록한다. 운영 발송(Amazon SES)은 인증 방식을 정한 뒤 더한다.
 */
@Configuration(proxyBeanMethods = false)
class MailConfig {
    @Bean
    fun sendMailPort(
        @Value("\${plasurf.mail.sender:}") sender: String,
        // CONTRACT-GAP(#44): 접수 대기 시간이 계약에 없어 회원 API와 같은 5초로 둔다.
        @Value("\${plasurf.mail.send-timeout:5s}") timeout: Duration,
        transports: ObjectProvider<MailTransport>,
    ): SendMailPort {
        // 값을 잘못 적으면 발송기가 없는 채로 조용히 늘 실패한다. 시작할 때 막는다.
        require(sender in SENDERS) { "plasurf.mail.sender는 비우거나 ${SENDERS - ""} 중 하나여야 한다: '$sender'" }
        require(!timeout.isNegative && !timeout.isZero) { "plasurf.mail.send-timeout은 0보다 커야 한다" }
        return TimeLimitedMailSender(transports.ifAvailable, timeout)
    }

    @Bean
    @ConditionalOnProperty(name = ["plasurf.mail.sender"], havingValue = "smtp")
    fun smtpMailTransport(
        smtp: JavaMailSenderImpl,
        @Value("\${plasurf.mail.from}") from: String,
        clock: Clock,
    ): MailTransport {
        // spring.mail.host가 빈 문자열이어도 Spring Boot는 메일 클라이언트를 만든다. 그대로 두면 localhost로 조용히 접속한다.
        require(!smtp.host.isNullOrBlank()) { "plasurf.mail.sender=smtp이면 SMTP 서버 주소(ADMIN_SMTP_HOST)가 필요하다" }
        return SmtpMailTransport(smtp, from, clock)
    }

    @Bean
    @ConditionalOnProperty(name = ["plasurf.mail.sender"], havingValue = "memory")
    fun inMemoryMailTransport(): InMemoryMailTransport = InMemoryMailTransport()

    private companion object {
        val SENDERS = setOf("", "smtp", "memory")
    }
}
