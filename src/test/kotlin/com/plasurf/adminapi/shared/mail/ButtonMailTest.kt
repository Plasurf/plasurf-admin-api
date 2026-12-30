package com.plasurf.adminapi.shared.mail

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

class ButtonMailTest {
    @Test
    @DisplayName("HTML 본문에서는 특수문자를 바꾸고, 글 본문에는 원래 값을 쓴다")
    fun escapesHtmlOnly() {
        val mail =
            buttonMail(
                MailPurpose.INVITATION,
                to = "admin@example.com",
                subject = "A & B",
                before = listOf("<b>굵게</b> & '따옴표'"),
                button = "\"열기\" >",
                link = "https://admin.example/a?x=1&y=\"2\"#token=abc",
            )

        assertThat(mail.subject).isEqualTo("A & B")
        assertThat(mail.text).isEqualTo("<b>굵게</b> & '따옴표'\n\n\"열기\" >: https://admin.example/a?x=1&y=\"2\"#token=abc")
        assertThat(mail.html)
            .contains("<p>&lt;b&gt;굵게&lt;/b&gt; &amp; &#39;따옴표&#39;</p>")
            .contains("href=\"https://admin.example/a?x=1&amp;y=&quot;2&quot;#token=abc\"")
            .contains(">&quot;열기&quot; &gt;</a>")
    }

    @Test
    @DisplayName("링크 앞뒤 문단을 두 본문에서 같은 순서로 나눠 쓰고, 뒤 문단의 특수문자도 HTML에서만 바꾼다")
    fun keepsParagraphOrder() {
        val mail =
            buttonMail(
                MailPurpose.INVITATION,
                "admin@example.com",
                "제목",
                listOf("하나", "둘"),
                "열기",
                "https://a.example",
                listOf("<셋>"),
                "https://a.example",
            )

        assertThat(mail.text).isEqualTo("하나\n\n둘\n\nhttps://a.example\n\n<셋>")
        assertThat(mail.html).containsSubsequence("<p>하나</p>", "<p>둘</p>", "href=\"https://a.example\"", "<p>&lt;셋&gt;</p>")
    }
}
