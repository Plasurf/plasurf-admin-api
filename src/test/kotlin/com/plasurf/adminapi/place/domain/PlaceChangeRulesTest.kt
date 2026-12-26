package com.plasurf.adminapi.place.domain

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.catchThrowableOfType
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate

class PlaceChangeRulesTest {
    private val now = Instant.parse("2026-12-26T14:59:59.0000005Z")
    private val source = Change("전화")
    private val none = Change(null)

    private fun errors(
        changes: PlaceChanges,
        now: Instant = this.now,
    ): List<String> =
        catchThrowableOfType(PlaceInvalidException::class.java) { PlaceChangeRules.check(changes, now) }
            .fieldErrors
            .map { "${it.field}:${it.code}" }

    private fun assertAccepted(
        changes: PlaceChanges,
        now: Instant = this.now,
    ) {
        assertThatCode { PlaceChangeRules.check(changes, now) }.`as`("$changes").doesNotThrowAnyException()
    }

    @Test
    @DisplayName("확인 시각은 자르지 않은 현재 시각까지만 받는다")
    fun rejectsFutureVerification() {
        val changes = PlaceChanges(businessStatusSource = source)
        assertThat(errors(changes.copy(businessStatusVerifiedAt = Change(now.plusNanos(1)))))
            .containsExactly("businessStatusVerifiedAt:UNSUPPORTED_VALUE")
        assertAccepted(changes.copy(businessStatusVerifiedAt = Change(now)))
    }

    @Test
    @DisplayName("출처와 확인 시각은 한쪽만 보낼 수 없고, 휴업·폐업을 보내면서 둘 다 null로 비울 수 없다")
    fun requiresVerificationPair() {
        assertThat(errors(PlaceChanges(businessStatusSource = source))).containsExactly("businessStatusVerifiedAt:REQUIRED")
        assertThat(errors(PlaceChanges(businessStatusSource = none, businessStatusVerifiedAt = Change(now))))
            .containsExactly("businessStatusSource:REQUIRED")
        listOf(BusinessStatus.TEMPORARILY_CLOSED, BusinessStatus.CLOSED).forEach {
            assertThat(errors(PlaceChanges(businessStatus = it, businessStatusSource = none, businessStatusVerifiedAt = none)))
                .containsExactly("businessStatusSource:REQUIRED", "businessStatusVerifiedAt:REQUIRED")
        }
    }

    @Test
    @DisplayName("개업일은 한국 날짜로 오늘까지 받는다")
    fun rejectsFutureOpening() {
        val opening = PlaceChanges(openedOn = Change(LocalDate.of(2026, 12, 27)), openingSource = source)
        assertThat(errors(opening)).containsExactly("openedOn:UNSUPPORTED_VALUE")
        assertAccepted(opening, now.plusSeconds(1))
    }

    @Test
    @DisplayName("개업일과 출처 중 한쪽을 보내면서 다른 쪽을 비우면 비운 쪽을 알린다")
    fun rejectsHalfClearedOpening() {
        val date = Change(LocalDate.of(2020, 1, 2))
        assertThat(errors(PlaceChanges(openedOn = date, openingSource = none))).containsExactly("openingSource:REQUIRED")
        assertThat(errors(PlaceChanges(openedOn = none, openingSource = source))).containsExactly("openedOn:REQUIRED")
    }

    @Test
    @DisplayName("보낸 목록에 보낸 대표가 없으면 거절한다")
    fun primaryMustBeListed() {
        assertThat(errors(PlaceChanges(categoryCodes = setOf("cafe"), primaryCategoryCode = "bar")))
            .containsExactly("primaryCategoryCode:UNSUPPORTED_VALUE")
    }

    @Test
    @DisplayName("저장된 값을 봐야 알 수 있는 변경은 통과시킨다")
    fun leavesStoredStateToEditing() {
        listOf(
            PlaceChanges(),
            PlaceChanges(businessStatus = BusinessStatus.CLOSED),
            PlaceChanges(businessStatus = BusinessStatus.CLOSED, businessStatusSource = none),
            PlaceChanges(businessStatus = BusinessStatus.CLOSED, businessStatusVerifiedAt = none),
            PlaceChanges(businessStatusSource = none),
            PlaceChanges(businessStatusSource = none, businessStatusVerifiedAt = none),
            PlaceChanges(openedOn = Change(LocalDate.of(2020, 1, 2))),
            PlaceChanges(openingSource = none),
            PlaceChanges(openedOn = none, openingSource = none),
            PlaceChanges(primaryCategoryCode = "bar"),
            PlaceChanges(categoryCodes = setOf("bar")),
        ).forEach { assertAccepted(it) }
    }
}
