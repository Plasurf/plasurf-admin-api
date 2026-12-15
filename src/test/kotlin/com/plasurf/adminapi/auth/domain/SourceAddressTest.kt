package com.plasurf.adminapi.auth.domain

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

// plasurf-docs design/authentication.md "로그인 실패 제한"
class SourceAddressTest {
    @Test
    @DisplayName("X-Forwarded-For의 끝에서 두 번째 값을 쓰고, 그보다 앞의 값은 믿지 않는다")
    fun usesSecondToLastHop() {
        val source = SourceAddress.resolve(listOf("203.0.113.9, 198.51.100.7, 35.191.0.1"), "10.0.0.1")

        assertThat(source).isEqualTo(SourceAddress.resolve(emptyList(), "198.51.100.7"))
    }

    @Test
    @DisplayName("헤더가 여러 줄이면 온 순서대로 이어 한 목록으로 본다")
    fun joinsMultipleHeaderLines() {
        val source = SourceAddress.resolve(listOf("203.0.113.9", "198.51.100.7, 35.191.0.1"), "10.0.0.1")

        assertThat(source).isEqualTo(SourceAddress.resolve(emptyList(), "198.51.100.7"))
    }

    @Test
    @DisplayName("값이 둘 미만이거나 끝에서 두 번째 값이 IP 표기가 아니면 연결 주소를 쓴다")
    fun fallsBackToRemoteAddress() {
        val remote = SourceAddress.resolve(emptyList(), "10.0.0.1")

        assertThat(SourceAddress.resolve(listOf("35.191.0.1"), "10.0.0.1")).isEqualTo(remote)
        assertThat(SourceAddress.resolve(listOf("example.com, 35.191.0.1"), "10.0.0.1")).isEqualTo(remote)
        assertThat(SourceAddress.resolve(listOf("256.1.1.1, 35.191.0.1"), "10.0.0.1")).isEqualTo(remote)
        assertThat(SourceAddress.resolve(listOf("010.1.1.1, 35.191.0.1"), "10.0.0.1")).isEqualTo(remote)
        assertThat(SourceAddress.resolve(listOf("[::1], 35.191.0.1"), "10.0.0.1")).isEqualTo(remote)
        assertThat(SourceAddress.resolve(listOf("::zz, 35.191.0.1"), "10.0.0.1")).isEqualTo(remote)
    }

    @Test
    @DisplayName("IPv6는 /64로 묶고, IPv4로 바꿀 수 있는 IPv6는 같은 IPv4 출처가 된다")
    fun groupsIpv6ByPrefix() {
        val a = SourceAddress.resolve(emptyList(), "2001:db8:1:2:aaaa::1")
        val b = SourceAddress.resolve(emptyList(), "2001:db8:1:2:bbbb::2")
        val other = SourceAddress.resolve(emptyList(), "2001:db8:1:3::1")

        assertThat(a).isEqualTo(b).isNotEqualTo(other)
        assertThat(a.value).isEqualTo("2001:db8:1:2:0:0:0:0/64")
        assertThat(SourceAddress.resolve(emptyList(), "::ffff:198.51.100.7")).isEqualTo(SourceAddress.resolve(emptyList(), "198.51.100.7"))
    }

    @Test
    @DisplayName("연결 주소도 IP가 아니면 서버 오류로 끝내고, 값은 toString에 드러나지 않는다")
    fun rejectsNonIpRemoteAndHidesValue() {
        assertThatThrownBy { SourceAddress.resolve(emptyList(), "localhost") }.isInstanceOf(IllegalStateException::class.java)
        assertThat(SourceAddress.resolve(emptyList(), "198.51.100.7").toString()).doesNotContain("198")
    }
}
