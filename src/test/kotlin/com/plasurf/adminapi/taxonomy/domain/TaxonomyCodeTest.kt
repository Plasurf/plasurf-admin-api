package com.plasurf.adminapi.taxonomy.domain

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

// plasurf-docs design/api/admin.md "분류 코드 형식과 오류", "카테고리 아이콘 코드"
class TaxonomyCodeTest {
    @Test
    @DisplayName("코드는 영문 소문자로 시작하고 영문 소문자·숫자·밑줄로 된 2~32자이며 입력값 그대로 검사한다")
    fun parsesCodeFormat() {
        listOf("cafe", "pet_friendly", "ab", "a1", "a_", "a" + "b".repeat(31)).forEach { raw ->
            assertThat(TaxonomyCode.parse(raw)?.value).`as`(raw).isEqualTo(raw)
        }
        listOf("", "a", "A1", "Cafe", "1a", "_a", "a-b", "a b", " cafe", "cafe ", "cafe\n", "카페", "a" + "b".repeat(32)).forEach { raw ->
            assertThat(TaxonomyCode.parse(raw)).`as`(raw).isNull()
        }
    }

    @Test
    @DisplayName("아이콘은 계약의 13개만 허용하고 대소문자를 바꾸지 않는다")
    fun allowsOnlyListedIcons() {
        assertThat(CategoryIcon.entries.map { it.code }).containsExactly(
            "coffee",
            "utensils",
            "wine",
            "book",
            "palette",
            "trees",
            "shopping-bag",
            "scissors",
            "dumbbell",
            "plane",
            "stethoscope",
            "graduation-cap",
            "map-pin",
        )
        CategoryIcon.entries.forEach { assertThat(CategoryIcon.of(it.code)).isEqualTo(it) }
        listOf("Coffee", "heart", "", " coffee", "shopping_bag").forEach { assertThat(CategoryIcon.of(it)).`as`(it).isNull() }
    }
}
