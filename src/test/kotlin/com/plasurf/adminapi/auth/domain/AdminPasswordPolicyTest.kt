package com.plasurf.adminapi.auth.domain

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

// plasurf-docs design/api/README.md "비밀번호와 사용자명 오류", design/authentication.md "비밀번호 설정과 재설정"
class AdminPasswordPolicyTest {
    private val policy = AdminPasswordPolicy(setOf("Films+Pic+Galeries"))

    @Test
    @DisplayName("NFC로 바꾼 뒤 코드 포인트 15~128자만 받는다")
    fun checksLengthInCodePoints() {
        assertThat(policy.check("a".repeat(14))).isEqualTo(PasswordRejection.TOO_SHORT)
        assertThat(policy.check("a".repeat(15))).isNull()
        assertThat(policy.check("a".repeat(128))).isNull()
        assertThat(policy.check("a".repeat(129))).isEqualTo(PasswordRejection.TOO_LONG)
        // 이모지는 UTF-16 두 단위지만 코드 포인트 하나다.
        assertThat(policy.check("😀".repeat(15))).isNull()
        assertThat(policy.check("😀".repeat(14))).isEqualTo(PasswordRejection.TOO_SHORT)
        // e + 결합 악센트(2개)는 NFC에서 é 하나다. 14 + 1 = 15자.
        assertThat(policy.check("a".repeat(14) + "é")).isNull()
        assertThat(policy.check("a".repeat(13) + "é")).isEqualTo(PasswordRejection.TOO_SHORT)
    }

    @Test
    @DisplayName("앞뒤 공백은 지우지 않고 길이에 넣는다")
    fun keepsSurroundingSpaces() {
        assertThat(policy.check(" " + "a".repeat(13) + " ")).isNull()
    }

    @Test
    @DisplayName("차단 목록은 대소문자를 무시하고 비교한다")
    fun blocksListedPasswordsIgnoringCase() {
        assertThat(policy.check("films+pic+galeries")).isEqualTo(PasswordRejection.BLOCKED)
        assertThat(policy.check("FILMS+PIC+GALERIES")).isEqualTo(PasswordRejection.BLOCKED)
        assertThat(policy.check("films+pic+galeries!")).isNull()
    }
}
