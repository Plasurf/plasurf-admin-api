package com.plasurf.adminapi.shared.mail.smtp

import com.plasurf.adminapi.shared.mail.MailDeliveryStatus
import com.plasurf.adminapi.shared.mail.MailMessage
import com.plasurf.adminapi.shared.mail.MailPurpose
import com.plasurf.adminapi.shared.mail.TimeLimitedMailSender
import com.plasurf.adminapi.support.RecordingMailMetrics
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ApplicationContextInitializer
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.core.env.StandardEnvironment
import org.springframework.mail.javamail.JavaMailSenderImpl
import org.springframework.test.context.ContextConfiguration
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.time.Clock
import java.time.Duration

// STARTTLS 값을 주지 않으면 켜고 필수로 둔다. 설정을 빠뜨려도 링크가 평문으로 나가지 않게 한다.
@SpringBootTest(classes = [SmtpMailTransportTest.MailOnly::class])
@ContextConfiguration(initializers = [SmtpStartTlsDefaultTest.WithoutEnvironmentVariables::class])
class SmtpStartTlsDefaultTest {
    /** 환경 변수를 넣어 둔 셸에서 테스트를 돌려도 STARTTLS 값이 없는 상태가 되게 환경 변수를 뺀다. */
    class WithoutEnvironmentVariables : ApplicationContextInitializer<ConfigurableApplicationContext> {
        override fun initialize(context: ConfigurableApplicationContext) {
            context.environment.propertySources.remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME)
        }
    }

    @Autowired
    private lateinit var mailSender: JavaMailSenderImpl

    @Test
    @DisplayName("값이 없으면 STARTTLS를 켜고 필수로 해서, TLS 없는 서버에는 메일을 넘기지 않고 실패한다")
    fun refusesPlaintextByDefault() {
        Mailpit.clear()

        val status =
            runBlocking {
                val transport = SmtpMailTransport(mailSender, "no-reply@plasurf.com", Clock.systemUTC())
                TimeLimitedMailSender(transport, Duration.ofSeconds(10), RecordingMailMetrics())
                    .send(MailMessage(MailPurpose.INVITATION, "user@example.com", "제목", "본문"))
            }

        assertThat(mailSender.javaMailProperties)
            .containsEntry("mail.smtp.starttls.enable", "true")
            .containsEntry("mail.smtp.starttls.required", "true")
        assertThat(status).isEqualTo(MailDeliveryStatus.FAILED)
        assertThat(Mailpit.messages().size()).isZero()
    }

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun smtp(registry: DynamicPropertyRegistry) {
            registry.add("ADMIN_SMTP_HOST") { Mailpit.host }
            registry.add("ADMIN_SMTP_PORT") { Mailpit.smtpPort }
        }
    }
}
