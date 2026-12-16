package com.plasurf.adminapi.config

import com.plasurf.adminapi.auth.domain.AdminPasswordPolicy
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * 관리자 새 비밀번호 정책. 차단 목록은 저장소의 `password-blocklist.txt`(SecLists, MIT 고지는 `THIRD-PARTY-NOTICES`)다.
 * `#`으로 시작하는 줄은 출처 설명이다. 근거: plasurf-docs design/authentication.md "비밀번호 설정과 재설정"
 */
@Configuration(proxyBeanMethods = false)
class PasswordPolicyConfig {
    @Bean
    fun adminPasswordPolicy(): AdminPasswordPolicy {
        val stream = checkNotNull(javaClass.getResourceAsStream(BLOCKLIST)) { "$BLOCKLIST 가 없다" }
        val entries =
            stream.bufferedReader(Charsets.UTF_8).useLines { lines ->
                lines.filter { it.isNotEmpty() && !it.startsWith("#") }.toSet()
            }
        check(entries.isNotEmpty()) { "$BLOCKLIST 에 항목이 없다" }
        return AdminPasswordPolicy(entries)
    }

    private companion object {
        const val BLOCKLIST = "/password-blocklist.txt"
    }
}
