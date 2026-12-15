package com.plasurf.adminapi.config

import com.plasurf.adminapi.shared.mail.InMemoryMailTransport
import com.plasurf.adminapi.shared.mail.MailDeliveryStatus
import com.plasurf.adminapi.shared.mail.MailMessage
import com.plasurf.adminapi.shared.mail.SendMailPort
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.convert.ApplicationConversionService
import org.springframework.boot.mail.autoconfigure.MailSenderAutoConfiguration
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import java.time.Clock

// 메일 발송기 고르기 설정.
class MailConfigTest {
    private val runner =
        // 실제 앱처럼 "5s" 같은 값을 Duration으로 바꾸도록 Spring Boot의 변환기를 쓴다.
        ApplicationContextRunner {
            AnnotationConfigApplicationContext().apply { beanFactory.conversionService = ApplicationConversionService.getSharedInstance() }
        }.withUserConfiguration(MailConfig::class.java)
            .withBean(Clock::class.java, { Clock.systemUTC() })

    private val message = MailMessage("user@example.com", "제목", "본문")

    @Test
    @DisplayName("memory를 고르면 보내지 않고 메모리에 둔 뒤 접수로 답한다")
    fun memorySender() {
        runner.withPropertyValues("plasurf.mail.sender=memory").run { context ->
            val status = runBlocking { context.getBean(SendMailPort::class.java).send(message) }

            assertThat(status).isEqualTo(MailDeliveryStatus.ACCEPTED)
            assertThat(context.getBean(InMemoryMailTransport::class.java).sentTo("user@example.com")).containsExactly(message)
        }
    }

    @Test
    @DisplayName("발송기를 정하지 않으면 앱은 뜨고 발송은 늘 실패로 기록된다")
    fun noSenderFails() {
        runner.run { context ->
            assertThat(context).hasNotFailed()
            assertThat(runBlocking { context.getBean(SendMailPort::class.java).send(message) }).isEqualTo(MailDeliveryStatus.FAILED)
        }
    }

    @Test
    @DisplayName("발송기 이름을 잘못 적거나 대기 시간이 0이면 앱이 시작하지 않는다")
    fun rejectsInvalidSettings() {
        listOf("plasurf.mail.sender=ses", "plasurf.mail.sender=SMTP", "plasurf.mail.send-timeout=0s").forEach { property ->
            runner.withPropertyValues(property).run { context -> assertThat(context).`as`(property).hasFailed() }
        }
    }

    @Test
    @DisplayName("smtp를 고르고 SMTP 서버 주소가 없으면 앱이 시작하지 않는다")
    fun smtpNeedsServer() {
        // 실제 설정처럼 주소를 빈 문자열로 넣어도 메일 자동 설정은 클라이언트를 만든다. 그래도 시작을 막아야 한다.
        runner
            .withConfiguration(AutoConfigurations.of(MailSenderAutoConfiguration::class.java))
            .withPropertyValues("plasurf.mail.sender=smtp", "plasurf.mail.from=no-reply@plasurf.com", "spring.mail.host=")
            .run { context ->
                assertThat(context).hasFailed()
                assertThat(context.startupFailure).rootCause().hasMessageContaining("ADMIN_SMTP_HOST")
            }
    }
}
