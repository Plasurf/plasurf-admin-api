package com.plasurf.adminapi.taxonomy.adapter.inbound.web

import com.plasurf.adminapi.shared.error.ValidationFailedException
import com.plasurf.adminapi.shared.input.InputNormalization
import com.plasurf.adminapi.shared.input.web.RequestBodyErrors
import com.plasurf.adminapi.taxonomy.application.port.inbound.DescriptionChange
import com.plasurf.adminapi.taxonomy.domain.CategoryIcon
import com.plasurf.adminapi.taxonomy.domain.LabelType
import com.plasurf.adminapi.taxonomy.domain.TaxonomyCode
import com.plasurf.adminapi.taxonomy.domain.TaxonomyInvalidException
import tools.jackson.databind.JsonNode

/**
 * 카테고리·레이블 요청 값의 해석과 검사. 근거: plasurf-docs design/api/admin.md "분류 이름과 활성 여부",
 * "분류 코드 형식과 오류", "카테고리 아이콘 코드", "분류 설명과 레이블 타입",
 * design/api/README.md "공통 형식"(부분 갱신: 생략은 유지, `null`은 허용한 필드에서만), "요청 형식과 필드 값 검증"
 *
 * 본문 오류는 모두 모은 뒤 [RequestBodyErrors.throwIfAny]에서 던진다. 필수·`null`·타입 오류(`VALIDATION_FAILED`, `fieldErrors` 없음)가
 * 값 오류(`TAXONOMY_INVALID`)보다 먼저다. 둘이 함께 있으면 `VALIDATION_FAILED`만 보낸다.
 */
internal object TaxonomyInput {
    /** 한 요청 본문의 오류 모음. 값 오류는 `TAXONOMY_INVALID`로 보낸다. */
    fun errors() = RequestBodyErrors(::TaxonomyInvalidException)

    /** 수정 경로의 코드. 형식이 틀리면 `400 VALIDATION_FAILED`다. */
    fun pathCode(raw: String): TaxonomyCode = TaxonomyCode.parse(raw) ?: throw ValidationFailedException()

    /** 등록 본문의 `code`. 없거나 문자열이 아니면 `VALIDATION_FAILED`, 규칙을 어긴 문자열이면 `TAXONOMY_INVALID`다. */
    fun bodyCode(
        node: JsonNode?,
        errors: RequestBodyErrors,
    ): TaxonomyCode? {
        val raw = errors.string(node) ?: return null
        return TaxonomyCode.parse(raw) ?: errors.invalid("code", "INVALID_FORMAT")
    }

    /**
     * 표시 이름. 공통 입력 기준대로 앞뒤 공백 제거 → NFC 값을 저장한다(policies/product-policy.md "공통 입력 기준").
     * 등록에서 생략하거나 문자열이 아니면(`null` 포함) `VALIDATION_FAILED`, 정리한 값이 1~50 코드 포인트가 아니거나 저장할 수 없는
     * 문자가 있으면 `TAXONOMY_INVALID`다.
     * @param required 등록이면 `true`. 수정에서 생략하면 `null`(유지)이다
     */
    fun name(
        node: JsonNode?,
        required: Boolean,
        errors: RequestBodyErrors,
    ): String? {
        if (node == null && !required) return null
        val raw = errors.string(node) ?: return null
        if (InputNormalization.hasUnstorableCharacter(raw)) return errors.invalid("name", "INVALID_FORMAT")
        val name = InputNormalization.text(raw)
        return when {
            name.isEmpty() -> errors.invalid("name", "REQUIRED")
            InputNormalization.codePointLength(name) > NAME_MAX_LENGTH -> errors.invalid("name", "TOO_LONG")
            else -> name
        }
    }

    /**
     * 카테고리 아이콘. 등록에서 생략하거나 등록·수정에서 문자열이 아닌 값(`null` 포함)이면 `VALIDATION_FAILED`, 지원 목록에 없는
     * 문자열이면 `TAXONOMY_INVALID`다.
     * @param required 등록이면 `true`. 수정에서 생략하면 `null`(유지)이다
     */
    fun icon(
        node: JsonNode?,
        required: Boolean,
        errors: RequestBodyErrors,
    ): CategoryIcon? {
        if (node == null && !required) return null
        val raw = errors.string(node) ?: return null
        return CategoryIcon.of(raw) ?: errors.invalid("iconCode", "UNSUPPORTED_VALUE")
    }

    /**
     * 관리자용 설명. 생략하면 `null`(등록은 비움, 수정은 유지)이고, `null`이나 정리한 뒤 빈 문자열은 비우기다.
     * 문자열도 `null`도 아니면 `VALIDATION_FAILED`, 저장할 수 없는 문자가 있거나 정리한 값이 500 코드 포인트를 넘으면 `TAXONOMY_INVALID`다.
     */
    fun description(
        node: JsonNode?,
        errors: RequestBodyErrors,
    ): DescriptionChange? {
        if (node == null) return null
        if (node.isNull) return DescriptionChange(null)
        val raw = errors.string(node) ?: return null
        if (InputNormalization.hasUnstorableCharacter(raw)) return errors.invalid("description", "INVALID_FORMAT")
        val description = InputNormalization.optionalText(raw)
        if (description != null && InputNormalization.codePointLength(description) > DESCRIPTION_MAX_LENGTH) {
            return errors.invalid("description", "TOO_LONG")
        }
        return DescriptionChange(description)
    }

    /**
     * 레이블 타입. 등록에서 생략하거나 등록·수정에서 문자열이 아닌 값(`null` 포함)이면 `VALIDATION_FAILED`, 허용 목록에 없는
     * 문자열이면 `TAXONOMY_INVALID`다.
     * @param required 등록이면 `true`. 수정에서 생략하면 `null`(유지)이다
     */
    fun labelType(
        node: JsonNode?,
        required: Boolean,
        errors: RequestBodyErrors,
    ): LabelType? {
        if (node == null && !required) return null
        val raw = errors.string(node) ?: return null
        return LabelType.of(raw) ?: errors.invalid("type", "UNSUPPORTED_VALUE")
    }

    /** 표시 순서. 생략하면 `null`. JSON 정수이고 DB `integer` 범위여야 한다. `null`·소수·문자열은 `VALIDATION_FAILED`다. */
    fun sortOrder(
        node: JsonNode?,
        errors: RequestBodyErrors,
    ): Int? {
        if (node == null) return null
        return if (node.isInt) node.intValue() else errors.malformed()
    }

    /** 활성 여부. 생략하면 `null`. JSON 불리언이어야 한다. */
    fun active(
        node: JsonNode?,
        errors: RequestBodyErrors,
    ): Boolean? {
        if (node == null) return null
        return if (node.isBoolean) node.booleanValue() else errors.malformed()
    }

    /** 표시 이름의 최대 길이(코드 포인트). */
    private const val NAME_MAX_LENGTH = 50

    /** 설명의 최대 길이(코드 포인트). */
    private const val DESCRIPTION_MAX_LENGTH = 500
}
