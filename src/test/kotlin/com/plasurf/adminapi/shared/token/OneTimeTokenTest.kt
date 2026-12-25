package com.plasurf.adminapi.shared.token

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.HexFormat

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

    @Test
    @DisplayName("이미 보낸 링크 토큰의 해시는 바뀌지 않는다")
    fun keepsStoredHashFormat() {
        // 값은 `printf '<토큰>' | shasum -a 256`으로 따로 계산했다. 바뀌면 이미 저장된 링크를 찾지 못한다.
        val token = "plasurf-fixed-token-for-hash-compat-0123456"

        assertThat(OneTimeToken.isWellFormed(token)).isTrue()
        assertThat(HexFormat.of().formatHex(OneTimeToken.hashOf(token)))
            .isEqualTo("321e643527b7e14ce55c96a2aaf16f61249de6937cd30fbe45058a1154f00041")
    }
}
