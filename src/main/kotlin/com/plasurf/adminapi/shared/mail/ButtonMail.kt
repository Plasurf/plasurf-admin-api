package com.plasurf.adminapi.shared.mail

/**
 * 안내 문단 하나와 링크 버튼 하나로 된 메일. HTML을 못 여는 메일 앱에는 버튼 대신 링크 주소를 글로 보여 준다.
 * HTML 본문에서는 특수문자를 바꿔 넣고, 글 본문에는 원래 값을 쓴다.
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
        |<p>${escapeHtml(body)}</p>
        |<p><a href="${escapeHtml(link)}" style="$BUTTON_STYLE">${escapeHtml(button)}</a></p>
        |</body>
        |</html>
        """.trimMargin(),
)

private const val BUTTON_STYLE =
    "display:inline-block;padding:12px 20px;border-radius:6px;background:#111827;color:#ffffff;text-decoration:none"

// `&`를 먼저 바꿔야 뒤에서 만든 `&lt;` 같은 표기를 다시 바꾸지 않는다.
private fun escapeHtml(value: String) =
    value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")
