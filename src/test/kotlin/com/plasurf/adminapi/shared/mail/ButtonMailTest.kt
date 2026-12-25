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
                to = "admin@example.com",
                subject = "A & B",
                body = "<b>굵게</b> & '따옴표'",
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
}
