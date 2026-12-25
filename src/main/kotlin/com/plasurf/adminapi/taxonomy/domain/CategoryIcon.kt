package com.plasurf.adminapi.taxonomy.domain

/**
 * 카테고리에 고를 수 있는 아이콘. 회원 웹과 관리자 웹이 지원하는 선택지다.
 * 근거: plasurf-docs design/api/admin.md "카테고리 아이콘 코드", openapi/admin/taxonomy.yaml `AdminCategoryCreate.iconCode`
 *
 * API 값과 DB `icon_code` 값이 같다. 장소의 대표 카테고리 아이콘으로 회원 API도 같은 값을 읽는다(data-model `place_categories`).
 */
enum class CategoryIcon(
    val code: String,
) {
    COFFEE("coffee"),
    UTENSILS("utensils"),
    WINE("wine"),
    BOOK("book"),
    PALETTE("palette"),
    TREES("trees"),
    SHOPPING_BAG("shopping-bag"),
    SCISSORS("scissors"),
    DUMBBELL("dumbbell"),
    PLANE("plane"),
    STETHOSCOPE("stethoscope"),
    GRADUATION_CAP("graduation-cap"),
    MAP_PIN("map-pin"),
    ;

    companion object {
        /** 허용 목록에 있으면 아이콘, 아니면 `null`. */
        fun of(code: String): CategoryIcon? = entries.firstOrNull { it.code == code }
    }
}
