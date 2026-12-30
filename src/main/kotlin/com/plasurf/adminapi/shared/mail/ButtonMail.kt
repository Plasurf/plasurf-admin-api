package com.plasurf.adminapi.shared.mail

/**
 * 안내 문단과 링크 버튼 하나로 된 메일. HTML을 못 여는 메일 앱에는 버튼 대신 링크 주소를 글로 보여 준다.
 * HTML 본문에서는 특수문자를 바꿔 넣고, 글 본문에는 원래 값을 쓴다.
 *
 * @param before 링크 앞의 문단
 * @param after 링크 뒤의 문단
 * @param textLink 글 본문에서 링크 자리에 넣을 줄
 */
fun buttonMail(
    purpose: MailPurpose,
    to: String,
    subject: String,
    before: List<String>,
    button: String,
    link: String,
    after: List<String> = emptyList(),
    textLink: String = "$button: $link",
) = MailMessage(
    purpose = purpose,
    to = to,
    subject = subject,
    text = (before + textLink + after).joinToString("\n\n"),
    html =
        """
        |<!DOCTYPE html>
        |<html lang="ko">
        |<body>
        |${(before.map(::paragraph) + buttonParagraph(button, link) + after.map(::paragraph)).joinToString("\n")}
        |</body>
        |</html>
        """.trimMargin(),
)

private fun paragraph(text: String) = "<p>${escapeHtml(text)}</p>"

private fun buttonParagraph(
    button: String,
    link: String,
) = """<p><a href="${escapeHtml(link)}" style="$BUTTON_STYLE">${escapeHtml(button)}</a></p>"""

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
