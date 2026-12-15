package com.plasurf.adminapi.auth.adapter.outbound.crypto

import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

// plasurf-docs design/authentication.md "비밀번호 설정과 재설정"
class Argon2PasswordHashAdapterTest {
    private val adapter = Argon2PasswordHashAdapter()

    @Test
    @DisplayName("해시는 계약 매개변수(19 MiB, 2회, 병렬 1)를 담은 Argon2id 인코딩 문자열이고 같은 비밀번호도 솔트가 달라 매번 다르다")
    fun hashUsesContractParameters() =
        runTest {
            val first = adapter.hash(PASSWORD)

            assertThat(first).startsWith("\$argon2id\$v=19\$m=19456,t=2,p=1\$")
            assertThat(adapter.hash(PASSWORD)).isNotEqualTo(first)
        }

    @Test
    @DisplayName("같은 비밀번호만 일치하고, 앞뒤 공백도 비밀번호의 일부다")
    fun matchesOnlySamePassword() =
        runTest {
            val hash = adapter.hash(PASSWORD)

            assertThat(adapter.matches(PASSWORD, hash)).isTrue()
            assertThat(adapter.matches("$PASSWORD ", hash)).isFalse()
            assertThat(adapter.matches("other password value", hash)).isFalse()
        }

    @Test
    @DisplayName("해시가 없으면 어떤 비밀번호도 일치하지 않는다")
    fun missingHashNeverMatches() =
        runTest {
            assertThat(adapter.matches(PASSWORD, null)).isFalse()
            assertThat(adapter.matches("", null)).isFalse()
        }

    private companion object {
        const val PASSWORD = "correct horse battery staple"
    }
}
