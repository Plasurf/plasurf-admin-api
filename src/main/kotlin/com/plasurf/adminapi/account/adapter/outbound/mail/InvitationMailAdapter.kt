package com.plasurf.adminapi.account.adapter.outbound.mail

import com.plasurf.adminapi.account.application.port.outbound.InvitationMailPort
import com.plasurf.adminapi.shared.mail.MailDeliveryStatus
import com.plasurf.adminapi.shared.mail.MailPurpose
import com.plasurf.adminapi.shared.mail.SendMailPort
import com.plasurf.adminapi.shared.mail.buttonMail
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component

/**
 * 관리자 초대 메일. 최초 초대와 재발급이 같은 제목과 본문을 쓴다.
 * 근거: plasurf-docs design/authentication.md "관리자 이메일 링크"
 *
 * 토큰은 서버로 전송되지 않는 프래그먼트에 넣어 접근 로그와 `Referer`에 남지 않게 한다. 관리자 웹 주소는 허용 출처
 * (`plasurf.security.allowed-origin`)와 같은 값이다. 토큰 원문은 이 메일에만 넣고, 받는 주소와 링크는 로그에 남기지 않는다.
 */
@Component
class InvitationMailAdapter(
    private val mail: SendMailPort,
    @Value("\${plasurf.security.allowed-origin}") private val adminWebOrigin: String,
) : InvitationMailPort {
    override suspend fun send(
        email: String,
        token: String,
    ): MailDeliveryStatus {
        val link = "$adminWebOrigin/invitation#token=$token"
        return mail.send(buttonMail(MailPurpose.INVITATION, email, SUBJECT, listOf(BODY), BUTTON, link))
    }

    private companion object {
        const val SUBJECT = "[Plasurf 관리자] 관리자 계정 초대"
        const val BODY =
            "Plasurf 관리자 계정에 초대되었습니다. 아래 버튼에서 비밀번호를 설정하면 계정이 활성화됩니다. " +
                "링크는 발송 후 24시간 동안 유효합니다. 예상하지 못한 초대라면 이 메일을 무시해 주세요."
        const val BUTTON = "비밀번호 설정"
    }
}
