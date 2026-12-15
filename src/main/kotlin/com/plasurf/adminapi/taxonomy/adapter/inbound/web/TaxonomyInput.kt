package com.plasurf.adminapi.taxonomy.adapter.inbound.web

import com.plasurf.adminapi.shared.error.DomainException
import com.plasurf.adminapi.shared.error.ErrorKind
import com.plasurf.adminapi.shared.error.FieldError
import com.plasurf.adminapi.shared.input.InputNormalization
import com.plasurf.adminapi.taxonomy.domain.CategoryIcon
import com.plasurf.adminapi.taxonomy.domain.TaxonomyCode
import com.plasurf.adminapi.taxonomy.domain.TaxonomyInvalidException
import tools.jackson.databind.JsonNode

/**
 * 카테고리·레이블 요청 값의 해석과 검사. 근거: plasurf-docs design/api/admin.md "분류 코드 형식과 오류", "카테고리 아이콘 코드",
 * design/api/README.md "공통 형식"(부분 갱신: 생략은 유지, `null`은 허용한 필드에서만), "오류와 재시도"
 *
 * 본문 오류는 모두 모은 뒤 [Errors.throwIfAny]에서 던진다. 형식·필수·타입 오류(`VALIDATION_FAILED`)가 업무 검증
 * (`TAXONOMY_INVALID`)보다 먼저다. 둘이 함께 있으면 `VALIDATION_FAILED`만 보낸다.
 */
internal object TaxonomyInput {
    /** 수정 경로의 코드. 형식이 틀리면 `400 VALIDATION_FAILED`와 [field] · `FORMAT`이다. */
    fun pathCode(
        raw: String,
        field: String,
    ): TaxonomyCode = TaxonomyCode.parse(raw) ?: throw validationFailed(listOf(FieldError(field, "FORMAT")))

    /** 등록 본문의 `code`. */
    fun bodyCode(
        node: JsonNode?,
        errors: Errors,
    ): TaxonomyCode? {
        // CONTRACT-GAP(#51): 계약 표에 필드(code)만 있고 필드 오류 코드가 없어, 없거나 null이면 REQUIRED, 문자열이 아니면 FORMAT으로 둔다.
        if (node == null || node.isNull) return errors.malformed(FieldError(CODE, "REQUIRED"))
        if (!node.isString) return errors.malformed(FieldError(CODE, "FORMAT"))
        return TaxonomyCode.parse(node.stringValue()) ?: errors.taxonomy(FieldError(CODE, "FORMAT"))
    }

    /**
     * 표시 이름. 공통 입력 기준대로 앞뒤 공백 제거 → NFC 값을 저장한다(policies/product-policy.md "공통 입력 기준").
     * @param required 등록이면 `true`. 수정에서 생략하면 `null`(유지)이다
     */
    fun name(
        node: JsonNode?,
        required: Boolean,
        errors: Errors,
    ): String? {
        if (node == null) return if (required) errors.malformed() else null
        // CONTRACT-GAP(#51): name의 길이 한도와 빈 값 오류가 계약에 없다. 비었거나 문자열이 아니거나 저장할 수 없는 문자가 있으면
        // fieldErrors 없는 VALIDATION_FAILED이고, 길이 한도는 두지 않는다.
        if (!node.isString) return errors.malformed()
        val raw = node.stringValue()
        if (InputNormalization.hasUnstorableCharacter(raw)) return errors.malformed()
        return InputNormalization.text(raw).ifEmpty { errors.malformed() }
    }

    /**
     * 카테고리 아이콘. 등록에서 생략하거나 등록·수정에서 허용하지 않는 값이면 `TAXONOMY_INVALID`와 `iconCode` 오류다.
     * 수정의 `null`은 허용하지 않는 값으로 본다.
     * @param required 등록이면 `true`. 수정에서 생략하면 `null`(유지)이다
     */
    fun icon(
        node: JsonNode?,
        required: Boolean,
        errors: Errors,
    ): CategoryIcon? {
        // CONTRACT-GAP(#51): iconCode 필드 오류 코드가 계약에 없어, 등록에서 없거나 null이면 REQUIRED, 그 밖의 허용하지 않는 값은 INVALID로 둔다.
        if (node == null) return if (required) errors.taxonomy(FieldError(ICON_CODE, "REQUIRED")) else null
        if (node.isNull && required) return errors.taxonomy(FieldError(ICON_CODE, "REQUIRED"))
        return node.takeIf { it.isString }?.let { CategoryIcon.of(it.stringValue()) } ?: errors.taxonomy(FieldError(ICON_CODE, "INVALID"))
    }

    /** 표시 순서. 생략하면 `null`. JSON 정수이고 DB `integer` 범위여야 한다. `null`·소수·문자열은 `VALIDATION_FAILED`다. */
    fun sortOrder(
        node: JsonNode?,
        errors: Errors,
    ): Int? {
        if (node == null) return null
        return if (node.isInt) node.intValue() else errors.malformed()
    }

    /** 활성 여부. 생략하면 `null`. JSON 불리언이어야 한다. */
    fun active(
        node: JsonNode?,
        errors: Errors,
    ): Boolean? {
        if (node == null) return null
        return if (node.isBoolean) node.booleanValue() else errors.malformed()
    }

    private fun validationFailed(fieldErrors: List<FieldError>) =
        DomainException(ErrorKind.INVALID, "VALIDATION_FAILED", "입력값을 확인해 주세요.", fieldErrors = fieldErrors)

    private const val CODE = "code"
    private const val ICON_CODE = "iconCode"

    /** 한 요청 본문의 오류 모음. 기록 함수는 값 자리에 `null`을 돌려줘 `return errors.malformed()`처럼 쓴다. */
    class Errors {
        private var malformed = false
        private val malformedFields = mutableListOf<FieldError>()
        private val taxonomyFields = mutableListOf<FieldError>()

        /** 형식·필수·타입 오류. 계약이 필드를 정한 경우만 [field]를 넘긴다(docs/conventions.md "오류 응답"). */
        fun <T> malformed(field: FieldError? = null): T? {
            malformed = true
            field?.let(malformedFields::add)
            return null
        }

        fun <T> taxonomy(field: FieldError): T? {
            taxonomyFields += field
            return null
        }

        fun throwIfAny() {
            if (malformed) throw validationFailed(malformedFields.toList())
            if (taxonomyFields.isNotEmpty()) throw TaxonomyInvalidException(taxonomyFields.toList())
        }
    }
}
