package com.plasurf.adminapi.shared.input.web

import com.plasurf.adminapi.shared.error.DomainException
import com.plasurf.adminapi.shared.error.ErrorKind
import com.plasurf.adminapi.shared.error.FieldError
import com.plasurf.adminapi.shared.error.ValidationFailedException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.catchThrowableOfType
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

class RequestBodyErrorsTest {
    private class SampleInvalidException(
        fields: List<FieldError>,
    ) : DomainException(ErrorKind.INVALID, "SAMPLE_INVALID", "표본", fieldErrors = fields)

    private val errors = RequestBodyErrors(::SampleInvalidException)

    private fun json(value: String): JsonNode = JsonMapper.builder().build().readTree(value)

    @Test
    @DisplayName("오류가 없으면 던지지 않고 읽은 값을 돌려준다")
    fun passesWithoutErrors() {
        val id = "0f8fad5b-d9cb-469f-a165-70867728950e"

        assertThat(errors.string(json("\"값\""))).isEqualTo("값")
        assertThat(errors.uuid(json("\"$id\""))).hasToString(id)
        assertThatCode { errors.throwIfAny() }.doesNotThrowAnyException()
    }

    @Test
    @DisplayName("생략, null, 다른 타입, 표준형이 아닌 UUID는 필드 오류 없는 VALIDATION_FAILED다")
    fun reportsMalformedValues() {
        val cases: List<(RequestBodyErrors) -> Any?> =
            listOf(
                { it.string(null) },
                { it.string(json("null")) },
                { it.string(json("1")) },
                { it.uuid(null) },
                { it.uuid(json("\"1-1-1-1-1\"")) },
            )

        cases.forEach { read ->
            val each = RequestBodyErrors(::SampleInvalidException)
            assertThat(read(each)).isNull()
            val thrown = catchThrowableOfType(ValidationFailedException::class.java) { each.throwIfAny() }
            assertThat(thrown.code).isEqualTo("VALIDATION_FAILED")
            assertThat(thrown.fieldErrors).isEmpty()
        }
    }

    @Test
    @DisplayName("값 오류는 모아서 기능의 예외로 던진다")
    fun collectsInvalidValues() {
        errors.invalid<String>("name", "TOO_LONG")
        errors.invalid<String>("code", "INVALID_FORMAT")

        val thrown = catchThrowableOfType(SampleInvalidException::class.java) { errors.throwIfAny() }

        assertThat(thrown.fieldErrors).containsExactly(FieldError("name", "TOO_LONG"), FieldError("code", "INVALID_FORMAT"))
    }

    @Test
    @DisplayName("값 오류를 먼저 기록해도 형식 오류가 있으면 VALIDATION_FAILED만 던진다")
    fun malformedWinsOverInvalid() {
        errors.invalid<String>("name", "TOO_LONG")
        errors.malformed<String>()

        catchThrowableOfType(ValidationFailedException::class.java) { errors.throwIfAny() }.let {
            assertThat(it).isNotNull()
            assertThat(it.fieldErrors).isEmpty()
        }
    }
}
