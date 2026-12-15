package com.plasurf.adminapi.auth.domain

import java.net.Inet6Address
import java.net.InetAddress

/**
 * 로그인 실패 집계(`SOURCE`)의 접속 출처. IPv4는 그대로, IPv6는 /64로 묶은 문자열이다.
 * 근거: plasurf-docs design/authentication.md "로그인 실패 제한", design/data-model.md `login_throttles.scope_key`
 *
 * plasurf-api `SourceAddress`와 같은 규칙이다. IP는 로그에 남기지 않으므로 [toString]이 값을 가린다.
 */
class SourceAddress private constructor(
    val value: String,
) {
    override fun equals(other: Any?): Boolean = other is SourceAddress && other.value == value

    override fun hashCode(): Int = value.hashCode()

    override fun toString(): String = "SourceAddress(<hidden>)"

    companion object {
        private const val IPV6_PREFIX_BYTES = 8
        private const val OCTET = "(25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9])"
        private val IPV4 = Regex("$OCTET(\\.$OCTET){3}")
        private val IPV6 = Regex("[0-9A-Fa-f:.]+")

        /**
         * `X-Forwarded-For`의 끝에서 두 번째 값을 쓴다. HTTPS 로드밸런서가 클라이언트 IP와 로드밸런서 IP를 이 순서로 덧붙인다는
         * 가정이고, 그보다 앞의 값은 클라이언트가 보낸 것이라 믿지 않는다. 헤더가 여러 줄이면 온 순서대로 이어 한 목록으로 본다.
         * 값이 둘 미만이거나(로드밸런서를 거치지 않은 로컬 실행) 끝에서 두 번째 값이 IP가 아니면 연결 주소를 쓴다.
         *
         * @param forwardedFor `X-Forwarded-For` 헤더 값들. 없으면 빈 목록
         * @param remoteAddress 연결의 원격 IP 문자열
         */
        fun resolve(
            forwardedFor: List<String>,
            remoteAddress: String?,
        ): SourceAddress {
            val hops = forwardedFor.flatMap { it.split(',') }.map { it.trim() }
            if (hops.size >= 2) parse(hops[hops.size - 2])?.let { return it }
            return remoteAddress?.let(::parse) ?: error("연결의 원격 주소가 IP 형식이 아니다")
        }

        /**
         * IP 표기만 해석한다. JDK 21에는 DNS를 조회하지 않는 `InetAddress.ofLiteral`(JDK 22)이 없어, 표기를 먼저 확인하고
         * `InetAddress.getByName`에 넘긴다. 이 메서드는 IPv4 숫자 표기와 `:`가 든 IPv6 표기는 DNS 없이 해석하고, 그 밖의 값은
         * DNS를 조회하므로 확인을 통과한 값만 넘긴다(계약: "IP 표기 해석에 DNS 조회를 쓰지 않는다").
         * IPv4로 바꿀 수 있는 IPv6(`::ffff:a.b.c.d`)는 IPv4로 돌아와 같은 출처로 묶인다.
         */
        private fun parse(text: String): SourceAddress? {
            val isLiteral = IPV4.matches(text) || (':' in text && IPV6.matches(text))
            if (!isLiteral) return null
            val address = runCatching { InetAddress.getByName(text) }.getOrNull() ?: return null
            if (address !is Inet6Address) return SourceAddress(address.hostAddress)
            val prefix = address.address.copyOf(IPV6_PREFIX_BYTES).copyOf(16)
            return SourceAddress(InetAddress.getByAddress(prefix).hostAddress + "/64")
        }
    }
}
