package com.plasurf.adminapi.auth.adapter.outbound.mail

import com.plasurf.adminapi.auth.application.port.outbound.PasswordResetMailPort
import com.plasurf.adminapi.shared.mail.MailDeliveryStatus
import com.plasurf.adminapi.shared.mail.MailPurpose
import com.plasurf.adminapi.shared.mail.SendMailPort
import com.plasurf.adminapi.shared.mail.buttonMail
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component

/**
 * 관리자 비밀번호 재설정 메일. 글 본문은 계약의 평문 본문 그대로이고, HTML 본문은 링크 자리에 버튼을 둔다.
 * 근거: plasurf-docs design/authentication.md "관리자 이메일 링크"
 *
 * 토큰은 서버로 전송되지 않는 프래그먼트에 넣어 접근 로그와 `Referer`에 남지 않게 한다.
 * 관리자 웹 주소는 허용 출처(`plasurf.security.allowed-origin`)와 같은 값이다. 받는 주소와 링크는 로그에 남기지 않는다.
 */
@Component
class PasswordResetMailAdapter(
    private val mail: SendMailPort,
    @Value("\${plasurf.security.allowed-origin}") private val adminWebOrigin: String,
) : PasswordResetMailPort {
    override suspend fun send(
        email: String,
        token: String,
    ): MailDeliveryStatus {
        val link = "$adminWebOrigin/password-reset/confirm#token=$token"
        return mail.send(buttonMail(MailPurpose.PASSWORD_RESET, email, SUBJECT, BEFORE_LINK, BUTTON, link, AFTER_LINK, textLink = link))
    }

    private companion object {
        const val SUBJECT = "[Plasurf 관리자] 비밀번호 재설정"
        val BEFORE_LINK =
            listOf(
                "Plasurf 관리자 계정의 비밀번호 재설정 요청을 받았습니다.",
                "아래 링크에서 새 비밀번호를 설정해 주세요. 링크는 30분 동안 유효하며 한 번만 사용할 수 있습니다.",
            )
        val AFTER_LINK = listOf("요청하지 않았다면 이 메일을 무시해 주세요. 비밀번호는 바뀌지 않습니다.")
        const val BUTTON = "새 비밀번호 설정"
    }
}
