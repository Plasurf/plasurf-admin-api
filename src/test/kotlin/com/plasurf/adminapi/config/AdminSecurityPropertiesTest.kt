package com.plasurf.adminapi.config

import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

// 허용 출처는 요청의 Origin과 문자열로 비교하므로, 브라우저가 보내는 형식이 아니면 시작할 때 거절한다.
// plasurf-docs infrastructure/deployment.md "쿠키와 요청 출처 검증"
class AdminSecurityPropertiesTest {
    @ParameterizedTest(name = "{0}")
    @DisplayName("브라우저가 보내는 Origin 형식(scheme://host[:port])이면 받는다")
    @ValueSource(strings = ["https://admin.plasurf.com", "http://127.0.0.1:3001", "http://localhost:8080"])
    fun acceptsSerializedOrigins(origin: String) {
        assertThatCode { AdminSecurityProperties(origin) }.doesNotThrowAnyException()
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("끝의 /, 경로, 기본 포트, 대문자, 스킴 누락, 다른 스킴, 사용자 정보가 있으면 시작할 때 거절한다")
    @ValueSource(
        strings = [
            "https://admin.plasurf.com/",
            "https://admin.plasurf.com/api",
            "https://admin.plasurf.com:443",
            "https://Admin.plasurf.com",
            "admin.plasurf.com",
            "ftp://admin.plasurf.com",
            "https://user@admin.plasurf.com",
            "",
        ],
    )
    fun rejectsOtherForms(origin: String) {
        assertThatThrownBy { AdminSecurityProperties(origin) }.isInstanceOf(IllegalArgumentException::class.java)
    }
}
