package com.plasurf.adminapi.shared.mail.smtp

import com.plasurf.adminapi.shared.mail.MailDeliveryStatus
import com.plasurf.adminapi.shared.mail.MailMessage
import com.plasurf.adminapi.shared.mail.MailPurpose
import com.plasurf.adminapi.shared.mail.TimeLimitedMailSender
import com.plasurf.adminapi.shared.mail.smtp.FakeSmtpServer.Behavior
import com.plasurf.adminapi.support.RecordingMailMetrics
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.boot.logging.LogLevel
import org.springframework.boot.logging.LoggingSystem
import org.springframework.boot.mail.autoconfigure.MailSenderAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.context.annotation.Configuration
import org.springframework.mail.javamail.JavaMailSenderImpl
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.net.ServerSocket
import java.time.Clock
import java.time.Duration

// SMTP 발송의 접수·실패·미확인 판정. 근거: plasurf-docs design/authentication.md "이메일 확인과 발송" 3, "초대 메일 접수 확인"
// 앱 전체 대신 메일 자동 설정만 띄워 application.yaml의 spring.mail 값이 실제로 들어가는지 본다.
@SpringBootTest(classes = [SmtpMailTransportTest.MailOnly::class])
@ExtendWith(OutputCaptureExtension::class)
class SmtpMailTransportTest {
    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration(MailSenderAutoConfiguration::class)
    class MailOnly

    @Autowired
    private lateinit var mailSender: JavaMailSenderImpl

    private val message =
        MailMessage(MailPurpose.INVITATION, "user@example.com", "[Plasurf 관리자] 초대", "https://admin.example/invite#token-abc")

    private fun transport(smtp: JavaMailSenderImpl = mailSender) = SmtpMailTransport(smtp, "no-reply@plasurf.com", Clock.systemUTC())

    @BeforeEach
    fun emptyMailbox() = Mailpit.clear()

    @Test
    @DisplayName("서버가 받으면 접수이고, 받는 주소·발신 주소·제목·본문이 그대로 담긴다")
    fun sendsMail() {
        val status = transport().send(message)

        assertThat(status).isEqualTo(MailDeliveryStatus.ACCEPTED)
        val summary = Mailpit.messages().single()
        assertThat(summary["To"][0]["Address"].asString()).isEqualTo("user@example.com")
        assertThat(summary["From"]["Address"].asString()).isEqualTo("no-reply@plasurf.com")
        assertThat(summary["Subject"].asString()).isEqualTo("[Plasurf 관리자] 초대")
        assertThat(Mailpit.message(summary["ID"].asString())["Text"].asString().trim()).isEqualTo(message.text)
    }

    @Test
    @DisplayName("HTML 본문이 있으면 텍스트와 함께 보내고, 없으면 텍스트만 보낸다")
    fun sendsHtmlWithTextAlternative() {
        transport().send(message.copy(html = "<p><a href=\"https://admin.example/invite#token-abc\">비밀번호 설정</a></p>"))
        val withHtml = Mailpit.message(Mailpit.messages().single()["ID"].asString())
        Mailpit.clear()
        transport().send(message)
        val textOnly = Mailpit.message(Mailpit.messages().single()["ID"].asString())

        assertThat(withHtml["Text"].asString().trim()).isEqualTo(message.text)
        assertThat(withHtml["HTML"].asString()).contains("href=\"https://admin.example/invite#token-abc\"", "비밀번호 설정")
        assertThat(textOnly["HTML"].asString()).isEmpty()
    }

    @Test
    @DisplayName("설정 파일의 시간 제한 5초, STARTTLS, 서버 인증서 대조, QUIT 안 기다림, 디버그 로그 끔이 발송기에 들어간다")
    fun appliesSettings() {
        assertThat(mailSender.javaMailProperties)
            .containsEntry("mail.smtp.connectiontimeout", "5000")
            .containsEntry("mail.smtp.timeout", "5000")
            .containsEntry("mail.smtp.writetimeout", "5000")
            .containsEntry("mail.smtp.starttls.enable", "false")
            .containsEntry("mail.smtp.starttls.required", "false")
            .containsEntry("mail.smtp.ssl.checkserveridentity", "true")
            .containsEntry("mail.smtp.quitwait", "false")
            .containsEntry("mail.debug", "false")
    }

    @Test
    @DisplayName("서버가 없으면 실패다")
    fun failsWithoutServer() {
        assertThat(deliver(smtpTo(closedPort()))).isEqualTo(MailDeliveryStatus.FAILED)
    }

    @Test
    @DisplayName("보내는 주소·받는 주소·본문 허락(354) 전에 끊기면 본문을 넘기지 않았으므로 실패다")
    fun failsWhenDisconnectedBeforeBody() {
        listOf(Behavior.DISCONNECT_AT_MAIL, Behavior.DISCONNECT_AT_RECIPIENT, Behavior.DISCONNECT_AT_DATA).forEach {
            assertThat(deliverTo(it)).`as`(it.name).isEqualTo(MailDeliveryStatus.FAILED)
        }
    }

    @Test
    @DisplayName("서버가 받는 주소나 본문을 오류 코드로 거절하면 실패다")
    fun failsWhenRejected() {
        listOf(Behavior.REJECT_RECIPIENT, Behavior.REJECT_AFTER_DATA).forEach {
            assertThat(deliverTo(it)).`as`(it.name).isEqualTo(MailDeliveryStatus.FAILED)
        }
    }

    @Test
    @DisplayName("본문을 보낸 뒤 접수 응답 없이 끊기거나 SMTP 읽기 시간 제한까지 답이 없으면 접수 미확인이다")
    fun unknownWhenReplyIsLost() {
        listOf(Behavior.DISCONNECT_AFTER_DATA, Behavior.SILENT_AFTER_DATA).forEach {
            assertThat(deliverTo(it)).`as`(it.name).isEqualTo(MailDeliveryStatus.UNKNOWN)
        }
    }

    @Test
    @DisplayName("접수 응답을 받은 뒤 끊겨도 접수다")
    fun acceptedWhenDisconnectedAfterReply() {
        assertThat(deliverTo(Behavior.ACCEPT_THEN_DISCONNECT)).isEqualTo(MailDeliveryStatus.ACCEPTED)
    }

    @Test
    @DisplayName("접수 응답 뒤 서버가 QUIT에 답하지 않아도 기다리지 않고 접수다")
    fun acceptedWithoutWaitingForQuitReply() {
        FakeSmtpServer(Behavior.ACCEPT_THEN_IGNORE_QUIT).use { server ->
            // 설정 파일의 값을 그대로 쓴다(SMTP 읽기 제한 5초). 발송 대기는 그보다 짧은 2초로 둔다.
            val smtp = JavaMailSenderImpl()
            smtp.host = "localhost"
            smtp.port = server.port
            smtp.javaMailProperties = mailSender.javaMailProperties

            val status = runBlocking { TimeLimitedMailSender(transport(smtp), Duration.ofSeconds(2), RecordingMailMetrics()).send(message) }

            assertThat(status).isEqualTo(MailDeliveryStatus.ACCEPTED)
        }
    }

    @Test
    @DisplayName("사용자명이 비어 있으면 비밀번호가 있어도 인증하지 않는다")
    fun skipsAuthWithoutUsername() {
        FakeSmtpServer(Behavior.ACCEPT_THEN_DISCONNECT).use { server ->
            val smtp = smtpTo(server.port)
            smtp.username = ""
            smtp.password = "leftover"

            transport(smtp).send(message)

            assertThat(server.commands).anyMatch { it.startsWith("EHLO") }
            assertThat(server.commands).noneMatch { it.startsWith("AUTH") }
        }
    }

    // Angus Mail은 java.util.logging으로 SMTP 대화와 주소를 남긴다. 상위 로거를 TRACE로 올려도 설정 파일의 OFF가 남는지 본다.
    // 근거: plasurf-docs infrastructure/operations.md "로그"
    @Test
    @DisplayName("상위 로그 수준을 TRACE로 올려도 발송 로그에 받는 주소와 본문의 링크가 남지 않는다")
    fun keepsAddressAndLinkOutOfLogs(output: CapturedOutput) {
        val logging = LoggingSystem.get(javaClass.classLoader)
        logging.setLogLevel("org.eclipse", LogLevel.TRACE)
        try {
            // 상위 로거를 올린 것이 실제 출력까지 닿는지 먼저 확인한다.
            java.util.logging.Logger
                .getLogger("org.eclipse.probe")
                .finest("probe-line")

            transport().send(
                MailMessage(MailPurpose.INVITATION, "secret-address@example.com", "제목", "https://admin.example/invite#secret-token"),
            )
        } finally {
            logging.setLogLevel("org.eclipse", null)
        }

        assertThat(output.all)
            .contains("probe-line")
            .doesNotContain("secret-address@example.com")
            .doesNotContain("secret-token")
    }

    private fun deliverTo(behavior: Behavior): MailDeliveryStatus = FakeSmtpServer(behavior).use { deliver(smtpTo(it.port)) }

    /** 발송 대기 제한(10초)보다 SMTP 읽기 제한(0.5초)을 짧게 둬 발송기의 판정을 본다. */
    private fun deliver(smtp: JavaMailSenderImpl) =
        runBlocking { TimeLimitedMailSender(transport(smtp), Duration.ofSeconds(10), RecordingMailMetrics()).send(message) }

    private fun smtpTo(port: Int) =
        JavaMailSenderImpl().apply {
            host = "localhost"
            this.port = port
            javaMailProperties["mail.smtp.timeout"] = "500"
        }

    private fun closedPort() = ServerSocket(0).use { it.localPort }

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun smtp(registry: DynamicPropertyRegistry) {
            registry.add("ADMIN_SMTP_HOST") { Mailpit.host }
            registry.add("ADMIN_SMTP_PORT") { Mailpit.smtpPort }
            registry.add("ADMIN_SMTP_STARTTLS") { false }
        }
    }
}
