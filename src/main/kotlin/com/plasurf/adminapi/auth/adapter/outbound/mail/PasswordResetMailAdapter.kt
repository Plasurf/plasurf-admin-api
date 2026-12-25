package com.plasurf.adminapi.auth.adapter.outbound.mail

import com.plasurf.adminapi.auth.application.port.outbound.PasswordResetMailPort
import com.plasurf.adminapi.shared.mail.MailDeliveryStatus
import com.plasurf.adminapi.shared.mail.SendMailPort
import com.plasurf.adminapi.shared.mail.buttonMail
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component

/**
 * 관리자 비밀번호 재설정 메일. 링크 경로는 plasurf-docs design/authentication.md "관리자 이메일 링크"다.
 * 토큰은 서버로 전송되지 않는 프래그먼트에 넣어 접근 로그와 `Referer`에 남지 않게 한다.
 *
 * CONTRACT-GAP(#81): 문구가 아직 계약에 없어 제안한 문구(Plasurf/plasurf-docs#92)를 먼저 쓴다. 다르게 정해지면 맞춘다.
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
    ): MailDeliveryStatus = mail.send(buttonMail(email, SUBJECT, BODY, BUTTON, "$adminWebOrigin/password-reset/confirm#token=$token"))

    private companion object {
        const val SUBJECT = "[Plasurf 관리자] 비밀번호 재설정"
        const val BODY =
            "Plasurf 관리자 계정의 비밀번호 재설정 요청을 받았습니다. 아래 버튼에서 새 비밀번호를 설정해 주세요. " +
                "링크는 30분 동안 유효하며 한 번만 사용할 수 있습니다. 요청하지 않았다면 이 메일을 무시해 주세요. " +
                "비밀번호는 바뀌지 않습니다."
        const val BUTTON = "새 비밀번호 설정"
    }
}
