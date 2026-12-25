package com.plasurf.adminapi.shared.input.web

import com.plasurf.adminapi.shared.error.DomainException
import com.plasurf.adminapi.shared.error.FieldError
import com.plasurf.adminapi.shared.error.ValidationFailedException
import com.plasurf.adminapi.shared.input.canonicalUuidOf
import tools.jackson.databind.JsonNode
import java.util.UUID

/**
 * 한 요청 본문의 오류 모음. 근거: plasurf-docs design/api/README.md "요청 형식과 필드 값 검증"
 *
 * 본문을 끝까지 읽어 오류를 모은 뒤 [throwIfAny]에서 던진다. 형식 오류(누락·`null`·타입·UUID 형식)가 하나라도 있으면
 * `VALIDATION_FAILED`만 보내고, 없을 때만 값 오류를 모아 기능의 오류로 보낸다.
 * 기록 함수는 값 자리에 `null`을 돌려줘 `?: errors.malformed()`처럼 쓴다.
 *
 * @param invalidValues 값 오류를 담을 기능의 예외. 예: `::ModerationInvalidException`
 */
class RequestBodyErrors(
    private val invalidValues: (List<FieldError>) -> DomainException,
) {
    private var malformed = false
    private val fields = mutableListOf<FieldError>()

    /** 형식 오류. 어느 필드인지는 응답에 넣지 않는다. */
    fun <T> malformed(): T? {
        malformed = true
        return null
    }

    /** 형식은 맞지만 기능의 규칙을 어긴 값. */
    fun <T> invalid(
        field: String,
        code: String,
    ): T? {
        fields += FieldError(field, code)
        return null
    }

    /** 필수 문자열. 생략, `null`, 문자열이 아닌 값은 형식 오류다. */
    fun string(node: JsonNode?): String? = if (node != null && node.isString) node.stringValue() else malformed()

    /** 필수 UUID 문자열. [string]의 오류에 더해 표준형이 아닌 값도 형식 오류다. */
    fun uuid(node: JsonNode?): UUID? = string(node)?.let { canonicalUuidOf(it) ?: malformed() }

    fun throwIfAny() {
        if (malformed) throw ValidationFailedException()
        if (fields.isNotEmpty()) throw invalidValues(fields.toList())
    }
}
