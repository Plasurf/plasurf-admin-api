package com.plasurf.adminapi.account.adapter.outbound.mail

import com.plasurf.adminapi.account.application.port.outbound.InvitationMailPort
import com.plasurf.adminapi.shared.mail.MailDeliveryStatus
import com.plasurf.adminapi.shared.mail.MailMessage
import com.plasurf.adminapi.shared.mail.SendMailPort
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component

/**
 * 관리자 초대 메일. 링크는 관리자 웹의 초대 수락 화면이다.
 *
 * CONTRACT-GAP(#59): 링크 경로·토큰 위치와 메일 문구가 계약에 없다. 관리자 웹(plasurf-admin-web)이 이미 읽는
 * `/invitation?token=…`을 쓰고, 문구는 임시로 정했다. 관리자 웹 주소는 허용 출처(`plasurf.security.allowed-origin`)와 같은
 * 값이다(관리자 웹과 API가 같은 출처, plasurf-docs infrastructure/deployment.md "도메인과 경로").
 * 토큰 원문은 이 메일에만 넣는다. 받는 주소·링크는 로그에 남기지 않는다([MailMessage.toString]).
 */
@Component
class InvitationMailAdapter(
    private val mail: SendMailPort,
    @Value("\${plasurf.security.allowed-origin}") private val adminWebOrigin: String,
) : InvitationMailPort {
    override suspend fun send(
        email: String,
        token: String,
    ): MailDeliveryStatus = mail.send(MailMessage(email, SUBJECT, bodyOf("$adminWebOrigin/invitation?token=$token")))

    private fun bodyOf(link: String) =
        """
        |Plasurf 관리자로 초대되었습니다.
        |
        |아래 링크에서 비밀번호를 설정하면 계정이 활성화됩니다. 링크는 24시간 동안 사용할 수 있습니다.
        |
        |$link
        |
        |초대받을 일이 없었다면 이 메일을 무시해 주세요.
        """.trimMargin()

    private companion object {
        // 제목에는 링크를 넣지 않는다(알림 미리보기와 메일 목록에 드러난다).
        const val SUBJECT = "[Plasurf 관리자] 초대"
    }
}
