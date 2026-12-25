package com.plasurf.adminapi.shared.mail.smtp

import com.plasurf.adminapi.shared.mail.MailDeliveryStatus
import com.plasurf.adminapi.shared.mail.MailMessage
import com.plasurf.adminapi.shared.mail.MailTransport
import jakarta.mail.Message
import jakarta.mail.MessagingException
import jakarta.mail.Session
import jakarta.mail.Transport
import jakarta.mail.internet.MimeMessage
import org.eclipse.angus.mail.smtp.SMTPAddressFailedException
import org.eclipse.angus.mail.smtp.SMTPSendFailedException
import org.eclipse.angus.mail.smtp.SMTPSenderFailedException
import org.springframework.mail.MailPreparationException
import org.springframework.mail.MailSendException
import org.springframework.mail.javamail.JavaMailSenderImpl
import org.springframework.mail.javamail.MimeMessageHelper
import java.io.OutputStream
import java.time.Clock
import java.util.Date

/**
 * SMTP로 메일을 보낸다. 로컬은 Mailpit이다. 운영은 Resend API(`shared/mail/resend`)로 보낸다.
 * 회원 API(plasurf-api)의 `SmtpEmailCodeSender`와 같은 판정이다.
 *
 * 접속 설정과 시간 제한은 `application.yaml`의 `spring.mail`이다.
 * [JavaMailSenderImpl.send]를 쓰지 않는다. 연결 실패와 전송 중 응답 유실을 같은 예외로 알려 접수 미확인을 가려낼 수 없다.
 * 본문에 일회용 링크가 들어가므로 JavaMail 디버그 로그(`mail.debug`)를 켜지 않는다.
 *
 * @param from 발신 주소. 근거: plasurf-docs infrastructure/deployment.md "이메일 발송 · Resend"
 */
class SmtpMailTransport(
    private val smtp: JavaMailSenderImpl,
    private val from: String,
    private val clock: Clock,
) : MailTransport {
    /**
     * 서버가 받았다고 답하면 접수, 오류 코드로 거절하거나 본문을 넘기기 전에 끊기면 실패, 본문을 넘기기 시작한 뒤 답을 받지
     * 못하면 접수 미확인이다.
     *
     * 근거: plasurf-docs design/authentication.md "초대 메일 접수 확인"(SMTP는 본문 전송 뒤의 최종 `250`이 접수)
     */
    override fun send(message: MailMessage): MailDeliveryStatus {
        val mime = compose(message)
        val transport = connect()
        try {
            transport.sendMessage(mime, mime.getRecipients(Message.RecipientType.TO))
            return MailDeliveryStatus.ACCEPTED
        } catch (e: MessagingException) {
            if (!mime.bodyStarted || rejected(e)) throw MailSendException("SMTP 서버가 메일을 받지 않았다", e)
            // 서버가 받았는데 답만 잃었을 수 있다. 애매하면 미확인으로 둬 자동으로 다시 보내지 않게 한다.
            return MailDeliveryStatus.UNKNOWN
        } finally {
            close(transport)
        }
    }

    private fun compose(message: MailMessage): TrackedMessage =
        try {
            TrackedMessage(smtp.session).also { mime ->
                MimeMessageHelper(mime, multipartModeOf(message), "UTF-8").apply {
                    setFrom(from)
                    setTo(message.to)
                    setSubject(message.subject)
                    if (message.html == null) setText(message.text) else setText(message.text, message.html)
                    setSentDate(Date.from(clock.instant()))
                }
                mime.saveChanges()
            }
        } catch (e: MessagingException) {
            throw MailPreparationException(e)
        }

    /** 여기서 실패하면 메일을 넘기기 전이라 실패다. */
    private fun connect(): Transport =
        try {
            smtp.session.getTransport("smtp").also { transport ->
                // 사용자명이 없으면 인증하지 않는다. 비밀번호만 넘기면 Jakarta Mail이 OS 계정 이름으로 인증을 시도해 같이 뺀다.
                val authenticate = !smtp.username.isNullOrBlank()
                transport.connect(
                    smtp.host,
                    smtp.port,
                    if (authenticate) smtp.username else null,
                    if (authenticate) smtp.password else null,
                )
            }
        } catch (e: MessagingException) {
            throw MailSendException("SMTP 서버에 연결하지 못했다", e)
        }

    /** 본문을 넘기기 시작했는지 기억하는 메일. Transport는 서버가 DATA를 354로 허락한 뒤에만 [writeTo]를 부른다. */
    private class TrackedMessage(
        session: Session,
    ) : MimeMessage(session) {
        @Volatile
        var bodyStarted = false
            private set

        override fun writeTo(
            os: OutputStream,
            ignoreList: Array<out String>?,
        ) {
            bodyStarted = true
            super.writeTo(os, ignoreList)
        }
    }

    private companion object {
        fun multipartModeOf(message: MailMessage): Int =
            if (message.html == null) MimeMessageHelper.MULTIPART_MODE_NO else MimeMessageHelper.MULTIPART_MODE_RELATED

        /**
         * 서버가 오류 코드(400 이상)로 답했는지 본다. 예외 종류만 보면 안 된다. Angus Mail은 답을 받기 전에 연결이 끊겨도
         * 코드 -1의 [SMTPSendFailedException]을 던진다.
         */
        fun rejected(e: MessagingException): Boolean =
            generateSequence(e as Exception?) { (it as? MessagingException)?.nextException }
                .map {
                    when (it) {
                        is SMTPSendFailedException -> it.returnCode
                        is SMTPAddressFailedException -> it.returnCode
                        is SMTPSenderFailedException -> it.returnCode
                        else -> -1
                    }
                }.any { it >= 400 }

        fun close(transport: Transport) {
            try {
                transport.close()
            } catch (e: MessagingException) {
                // 접수 여부는 이미 정해졌다. 닫기 실패로 결과를 바꾸지 않는다.
            }
        }
    }
}
