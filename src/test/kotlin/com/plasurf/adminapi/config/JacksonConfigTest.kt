package com.plasurf.adminapi.config

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import tools.jackson.databind.json.JsonMapper

// 타입이 틀린 입력은 400 VALIDATION_FAILED여야 한다 (plasurf-docs design/api/README.md "오류와 재시도").
@SpringBootTest
class JacksonConfigTest {
    @Autowired
    private lateinit var jsonMapper: JsonMapper

    @ParameterizedTest(name = "{0}")
    @DisplayName("문자열 필드에 JSON 숫자나 불리언이 오면 문자열로 바꾸지 않고 해석에 실패한다")
    @ValueSource(strings = ["""{"value":123}""", """{"value":1.5}""", """{"value":true}"""])
    fun nonTextualScalarsAreRejectedForStrings(json: String) {
        assertThatThrownBy { jsonMapper.readValue(json, Probe::class.java) }
            .isInstanceOf(tools.jackson.core.JacksonException::class.java)
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("JSON 문자열은 그대로 받는다")
    @ValueSource(strings = ["""{"value":"123"}""", """{"value":""}"""])
    fun textualValuesAreAccepted(json: String) {
        assertThat(jsonMapper.readValue(json, Probe::class.java).value).isNotNull()
    }

    data class Probe(
        val value: String,
    )
}
