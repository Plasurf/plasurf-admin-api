package com.plasurf.adminapi.shared.mail

/**
 * 보낼 메일 한 통. 문구와 링크는 메일을 보내는 도메인이 만든다.
 *
 * 받는 주소와 본문(일회용 링크가 들어간다)은 로그·예외 메시지에 넣지 않는다 (plasurf-docs infrastructure/operations.md "로그").
 * 그래서 [toString]에서 뺀다.
 *
 * @property purpose 지표에서 메일을 나누는 용도
 * @property html 버튼처럼 서식이 필요한 메일의 HTML 본문. 있으면 [text]와 함께 보내고, HTML을 못 여는 메일 앱은 [text]를 보여 준다
 */
data class MailMessage(
    val purpose: MailPurpose,
    val to: String,
    val subject: String,
    val text: String,
    val html: String? = null,
) {
    override fun toString(): String = "MailMessage(subject=$subject)"
}

/**
 * 발송 서비스가 메일을 받았는지. 근거: plasurf-docs design/authentication.md "이메일 확인과 발송" 3
 * (실패는 `FAILED`, 접수 미확인이나 시한 경과는 `UNKNOWN`)
 */
enum class MailDeliveryStatus {
    /** 발송 서비스가 받았다. Resend는 이메일 `id`를, SMTP는 본문 전송 뒤 최종 `250`을 돌려준 경우다. */
    ACCEPTED,

    /** 받지 않은 것이 확실하다. 같은 메일을 다시 보내도 중복이 생기지 않는다. */
    FAILED,

    /** 제한 시간 안에 받았는지 알지 못했다. 실제로는 받았을 수 있어 자동으로 다시 보내지 않는다. */
    UNKNOWN,
}
