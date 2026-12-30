package com.plasurf.adminapi.config

import com.plasurf.adminapi.shared.mail.MailDeliveryStatus
import com.plasurf.adminapi.shared.mail.MailMessage
import com.plasurf.adminapi.shared.mail.MailPurpose
import com.plasurf.adminapi.shared.mail.SendMailPort
import com.plasurf.adminapi.shared.mail.resend.ResendMailTransport
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.convert.ApplicationConversionService
import org.springframework.boot.mail.autoconfigure.MailSenderAutoConfiguration
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.core.env.MapPropertySource
import java.time.Clock

// 메일 발송기 고르기 설정.
class MailConfigTest {
    private val runner =
        // 실제 앱처럼 "5s" 같은 값을 Duration으로 바꾸도록 Spring Boot의 변환기를 쓴다.
        ApplicationContextRunner {
            AnnotationConfigApplicationContext().apply { beanFactory.conversionService = ApplicationConversionService.getSharedInstance() }
        }.withUserConfiguration(MailConfig::class.java)
            .withBean(Clock::class.java, { Clock.systemUTC() })
            .withBean(MeterRegistry::class.java, { SimpleMeterRegistry() })

    private val message = MailMessage(MailPurpose.INVITATION, "user@example.com", "제목", "본문")

    @Test
    @DisplayName("발송기를 정하지 않으면 앱은 뜨고 발송은 늘 실패로 기록된다")
    fun noSenderFails() {
        runner.run { context ->
            assertThat(context).hasNotFailed()
            assertThat(runBlocking { context.getBean(SendMailPort::class.java).send(message) }).isEqualTo(MailDeliveryStatus.FAILED)
        }
    }

    @Test
    @DisplayName("발송기 이름이 smtp나 resend가 아니거나(memory 포함) 대기 시간이 0이면 앱이 시작하지 않는다")
    fun rejectsInvalidSettings() {
        listOf(
            "plasurf.mail.sender=ses",
            "plasurf.mail.sender=SMTP",
            // 메일 없이 접수로 답하는 발송기는 운영 코드에서 뺐다. 예전 값을 넣어도 조용히 통과하지 않는다.
            "plasurf.mail.sender=memory",
            "plasurf.mail.send-timeout=0s",
        ).forEach { property ->
            runner.withPropertyValues(property).run { context -> assertThat(context).`as`(property).hasFailed() }
        }
    }

    @Test
    @DisplayName("resend를 고르면 Resend로 보내고, 키가 없거나 공백·줄바꿈이 섞이면 키를 드러내지 않고 시작을 막는다")
    fun resendNeedsApiKey() {
        // withPropertyValues는 값 끝의 줄바꿈을 잘라 내므로, 실제 환경 변수처럼 값을 그대로 넣는다.
        fun resend(key: String) =
            runner
                .withPropertyValues("plasurf.mail.sender=resend", "plasurf.mail.from=no-reply@plasurf.com")
                .withInitializer {
                    it.environment.propertySources.addFirst(MapPropertySource("key", mapOf("plasurf.mail.resend.api-key" to key)))
                }

        resend("test-only-key").run { context ->
            assertThat(context).hasSingleBean(ResendMailTransport::class.java)
        }
        listOf("", " ", "test-only-key\n", "test-only key").forEach { key ->
            resend(key).run { context ->
                assertThat(context).hasFailed()
                assertThat(context.startupFailure)
                    .rootCause()
                    .hasMessageContaining("ADMIN_RESEND_API_KEY")
                    .hasMessageNotContaining("test-only")
            }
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
