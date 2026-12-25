package com.plasurf.adminapi.shared.mail

/**
 * 안내 문단 하나와 링크 버튼 하나로 된 메일. HTML을 못 여는 메일 앱에는 버튼 대신 링크 주소를 글로 보여 준다.
 *
 * 값을 HTML에 그대로 넣는다. [body]와 [button]은 코드에 적은 문구, [link]는 시작할 때 검사한 출처와 Base64URL 토큰처럼
 * HTML에서 특별한 문자가 없는 값만 쓴다. 사용자가 입력한 값은 넣지 않는다.
 */
fun buttonMail(
    to: String,
    subject: String,
    body: String,
    button: String,
    link: String,
) = MailMessage(
    to = to,
    subject = subject,
    text = "$body\n\n$button: $link",
    html =
        """
        |<!DOCTYPE html>
        |<html lang="ko">
        |<body>
        |<p>$body</p>
        |<p><a href="$link" style="$BUTTON_STYLE">$button</a></p>
        |</body>
        |</html>
        """.trimMargin(),
)

private const val BUTTON_STYLE =
    "display:inline-block;padding:12px 20px;border-radius:6px;background:#111827;color:#ffffff;text-decoration:none"
