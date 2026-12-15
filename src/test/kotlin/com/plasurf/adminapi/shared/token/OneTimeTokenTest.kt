package com.plasurf.adminapi.shared.token

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

class OneTimeTokenTest {
    @Test
    @DisplayName("토큰은 base64url 43자이고 매번 다르며, 해시는 원문의 SHA-256이고 toString에 원문이 없다")
    fun generatesRandomTokens() {
        val first = OneTimeToken.generate()
        val second = OneTimeToken.generate()

        assertThat(first.value).matches("[A-Za-z0-9_-]{43}")
        assertThat(OneTimeToken.isWellFormed(first.value)).isTrue()
        assertThat(first.value).isNotEqualTo(second.value)
        assertThat(first.hash).isEqualTo(OneTimeToken.hashOf(first.value)).hasSize(32)
        assertThat(first.toString()).doesNotContain(first.value)
    }

    @Test
    @DisplayName("길이나 문자가 다르면 형식이 맞지 않는다")
    fun rejectsMalformed() {
        listOf("", "short", "a".repeat(42), "a".repeat(44), "+".repeat(43), "=".repeat(43)).forEach {
            assertThat(OneTimeToken.isWellFormed(it)).`as`(it).isFalse()
        }
    }
}
