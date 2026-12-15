package com.plasurf.adminapi.taxonomy.domain

/**
 * 카테고리·레이블 코드. 등록 뒤 바꾸지 않는 식별자다.
 * 근거: plasurf-docs design/api/admin.md "분류 코드 형식과 오류", design/data-model.md `place_categories`, `place_labels`
 *
 * 입력값 그대로 검사하고 저장한다(앞뒤 공백 제거·소문자 변환을 하지 않음). 형식이 틀렸을 때의 오류 코드는 입력 위치(본문·경로)에
 * 따라 달라서 여기서 정하지 않고 inbound web 어댑터가 정한다.
 */
@JvmInline
value class TaxonomyCode private constructor(
    val value: String,
) {
    override fun toString(): String = value

    companion object {
        private val FORMAT = Regex("^[a-z][a-z0-9_]{1,31}$")

        /** 형식이 맞으면 코드, 아니면 `null`. */
        fun parse(raw: String): TaxonomyCode? = if (FORMAT.matches(raw)) TaxonomyCode(raw) else null
    }
}
