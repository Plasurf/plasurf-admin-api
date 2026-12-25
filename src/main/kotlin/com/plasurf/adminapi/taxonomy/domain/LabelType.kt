package com.plasurf.adminapi.taxonomy.domain

/**
 * 레이블 타입. 근거: plasurf-docs design/api/admin.md "분류 설명과 레이블 타입", openapi/admin/taxonomy.yaml `AdminLabelType`
 *
 * API 값과 DB `type` 값이 같다(plasurf-infra V11 `chk_place_labels_type`).
 */
enum class LabelType(
    val code: String,
) {
    /** 음식 계열 */
    CUISINE("cuisine"),

    /** 대표 메뉴 */
    MENU("menu"),

    /** 분위기 */
    ATMOSPHERE("atmosphere"),

    /** 시설 */
    AMENITY("amenity"),

    /** 이용 조건 */
    VISIT_CONDITION("visit_condition"),
    ;

    companion object {
        /** 허용 목록에 있으면 타입, 아니면 `null`. */
        fun of(code: String): LabelType? = entries.firstOrNull { it.code == code }
    }
}
