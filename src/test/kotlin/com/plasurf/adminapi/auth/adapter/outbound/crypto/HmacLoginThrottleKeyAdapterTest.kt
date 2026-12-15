package com.plasurf.adminapi.auth.adapter.outbound.crypto

import com.plasurf.adminapi.auth.domain.SourceAddress
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

// plasurf-docs design/authentication.md "로그인 실패 제한"(전용 키, 32바이트 이상), design/data-model.md login_throttles
class HmacLoginThrottleKeyAdapterTest {
    private val source = SourceAddress.resolve(emptyList(), "198.51.100.7")

    @Test
    @DisplayName("키가 32바이트보다 짧거나 공백뿐이면 만들 수 없다")
    fun rejectsWeakKeys() {
        assertThatThrownBy { HmacLoginThrottleKeyAdapter("k".repeat(31)) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { HmacLoginThrottleKeyAdapter(" ".repeat(40)) }.isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    @DisplayName("같은 키와 값은 같은 32바이트 HMAC이 되고, 키가 다르면 달라지며 원문을 담지 않는다")
    fun digestsDeterministically() {
        val adapter = HmacLoginThrottleKeyAdapter("a".repeat(32))

        val keys = adapter.keysOf("admin@example.com", source)

        assertThat(keys.account).hasSize(32).isEqualTo(adapter.keysOf("admin@example.com", source).account)
        assertThat(keys.account).isNotEqualTo(HmacLoginThrottleKeyAdapter("b".repeat(32)).keysOf("admin@example.com", source).account)
        assertThat(String(keys.account, Charsets.ISO_8859_1)).doesNotContain("admin")
        assertThat(keys.source).isNotEqualTo(keys.account)
    }
}
