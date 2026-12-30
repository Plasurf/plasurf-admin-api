package com.plasurf.adminapi.config

import com.plasurf.adminapi.shared.mail.MailMetricsPort
import com.plasurf.adminapi.shared.mail.MailTransport
import com.plasurf.adminapi.shared.mail.SendMailPort
import com.plasurf.adminapi.shared.mail.TimeLimitedMailSender
import com.plasurf.adminapi.shared.mail.micrometer.MailMetricsAdapter
import com.plasurf.adminapi.shared.mail.resend.ResendMailTransport
import com.plasurf.adminapi.shared.mail.smtp.SmtpMailTransport
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.mail.javamail.JavaMailSenderImpl
import java.time.Clock
import java.time.Duration

/**
 * 메일 발송기 고르기. `plasurf.mail.sender`가 `resend`면 Resend API(운영), `smtp`면 `spring.mail` 서버(로컬 Mailpit)로
 * 보낸다. 비어 있으면 앱은 뜨고 발송은 늘 실패로 기록한다.
 *
 * 메일 없이 접수로 답하는 발송기(메모리 등)는 운영 코드에 두지 않는다. 설정을 잘못 넣으면 메일이 나가지 않았는데 초대 링크가
 * 활성화된다. 테스트는 테스트 소스의 설정으로 [SendMailPort]를 바꿔 끼운다(PR #46 리뷰).
 */
@Configuration(proxyBeanMethods = false)
class MailConfig {
    @Bean
    fun mailMetricsPort(registry: MeterRegistry): MailMetricsPort = MailMetricsAdapter(registry)

    @Bean
    fun sendMailPort(
        @Value("\${plasurf.mail.sender:}") sender: String,
        // 근거: plasurf-docs design/authentication.md "초대 메일 접수 확인"
        @Value("\${plasurf.mail.send-timeout:5s}") timeout: Duration,
        transports: ObjectProvider<MailTransport>,
        metrics: MailMetricsPort,
    ): SendMailPort {
        // 값을 잘못 적으면 발송기가 없는 채로 조용히 늘 실패한다. 시작할 때 막는다.
        require(sender in SENDERS) { "plasurf.mail.sender는 비우거나 ${SENDERS - ""} 중 하나여야 한다: '$sender'" }
        require(!timeout.isNegative && !timeout.isZero) { "plasurf.mail.send-timeout은 0보다 커야 한다" }
        return TimeLimitedMailSender(transports.ifAvailable, timeout, metrics)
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
    @ConditionalOnProperty(name = ["plasurf.mail.sender"], havingValue = "resend")
    fun resendMailTransport(
        @Value("\${plasurf.mail.resend.api-key:}") apiKey: String,
        @Value("\${plasurf.mail.from}") from: String,
        @Value("\${plasurf.mail.send-timeout:5s}") timeout: Duration,
        metrics: MailMetricsPort,
    ): MailTransport {
        // 줄바꿈이 섞인 키처럼 헤더에 넣을 수 없는 값은 보낼 때마다 실패한다. 시작할 때 막고, 메시지에 값을 넣지 않는다.
        require(API_KEY.matches(apiKey)) {
            "plasurf.mail.sender=resend이면 공백이나 줄바꿈이 없는 API 키(ADMIN_RESEND_API_KEY)가 필요하다"
        }
        return ResendMailTransport(apiKey, from, timeout, metrics)
    }

    private companion object {
        val SENDERS = setOf("", "smtp", "resend")
        val API_KEY = Regex("[\\x21-\\x7e]+")
    }
}
