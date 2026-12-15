package com.plasurf.adminapi.shared.page

import com.plasurf.adminapi.shared.error.DomainException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.Instant
import java.util.UUID

// plasurf-docs design/api/README.md "페이지 조회": limit는 1~100 정수, 기본 20, 범위 밖·정수 아님은 400 VALIDATION_FAILED
class PageLimitTest {
    @Test
    @DisplayName("limit가 없으면 20이고 1과 100은 받는다")
    fun acceptsDefaultAndBounds() {
        assertThat(PageLimit.parse(null).value).isEqualTo(20)
        assertThat(PageLimit.parse("1").value).isEqualTo(1)
        assertThat(PageLimit.parse("100").value).isEqualTo(100)
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("범위 밖이거나 정수가 아니면 VALIDATION_FAILED다")
    @ValueSource(strings = ["0", "101", "-1", "1.5", "", "abc", "2147483648"])
    fun rejectsInvalid(raw: String) {
        assertThatThrownBy { PageLimit.parse(raw) }
            .isInstanceOfSatisfying(DomainException::class.java) { assertThat(it.code).isEqualTo("VALIDATION_FAILED") }
    }

    @Test
    @DisplayName("한 건 더 읽은 결과로 다음 페이지 위치를 정하고, 넘치지 않으면 다음 위치가 없다")
    fun slicesByFetchingOneMore() {
        val limit = PageLimit.parse("2")
        val rows = (1..3).map { TimeIdPosition(Instant.EPOCH.plusSeconds(it.toLong()), UUID.randomUUID()) }

        val full = PageSlice.of(rows, limit) { it }
        val last = PageSlice.of(rows.take(2), limit) { it }

        assertThat(limit.fetchSize).isEqualTo(3)
        assertThat(full.items).containsExactly(rows[0], rows[1])
        assertThat(full.next).isEqualTo(rows[1])
        assertThat(last.items).hasSize(2)
        assertThat(last.next).isNull()
    }
}
