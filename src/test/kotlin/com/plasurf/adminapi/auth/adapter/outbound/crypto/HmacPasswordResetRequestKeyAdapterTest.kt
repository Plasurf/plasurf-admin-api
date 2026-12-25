package com.plasurf.adminapi.auth.adapter.outbound.crypto

import com.plasurf.adminapi.auth.domain.SourceAddress
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

// plasurf-docs design/data-model.md password_reset_requests: HMAC 입력에 용도·인증 영역·범위를 포함
class HmacPasswordResetRequestKeyAdapterTest {
    private val key = "test-only-password-reset-hmac-key-0123456789"
    private val source = SourceAddress.resolve(emptyList(), "198.51.100.7")

    private fun hmac(input: String): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key.toByteArray(), algorithm))
            doFinal(input.toByteArray())
        }

    @Test
    @DisplayName("용도·관리자 영역·범위를 앞에 붙여 HMAC하므로 값이 같아도 범위가 다르면 키가 다르다")
    fun includesPurposeRealmAndScope() {
        val keys = HmacPasswordResetRequestKeyAdapter(key).keysOf("198.51.100.7", source)

        assertThat(keys.source).isEqualTo(hmac("password_reset_requests:ADMIN:SOURCE:198.51.100.7"))
        assertThat(keys.email).isEqualTo(hmac("password_reset_requests:ADMIN:EMAIL:198.51.100.7"))
        assertThat(keys.source).isNotEqualTo(keys.email)
    }

    @Test
    @DisplayName("32바이트보다 짧거나 공백뿐인 키는 거부하고 메시지에 키를 넣지 않는다")
    fun rejectsWeakKey() {
        listOf("short-secret", " ".repeat(40)).forEach { weak ->
            assertThatThrownBy { HmacPasswordResetRequestKeyAdapter(weak) }
                .isInstanceOf(IllegalArgumentException::class.java)
                .hasMessageContaining("비밀번호 재설정 요청 집계")
                .hasMessageNotContaining("short-secret")
        }
    }
}
