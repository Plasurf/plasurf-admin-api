package com.plasurf.adminapi.place.domain

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowableOfType
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate

class PlaceEditingTest {
    private val now = Instant.parse("2026-12-26T00:00:00Z")
    private val earlier = now.minusSeconds(3600)

    private val creation =
        PlaceChanges(name = "장소", position = GeoPosition(37.5, 127.0), categoryCodes = setOf("cafe"), primaryCategoryCode = "cafe")

    private fun editing(
        categories: Set<String> = setOf("cafe", "bar"),
        labels: Set<String> = setOf("quiet"),
    ) = PlaceEditing(categories, labels, now)

    private val open = editing().create(creation)
    private val closed =
        open.copy(businessStatus = BusinessStatus.CLOSED, businessStatusSource = "현장", businessStatusVerifiedAt = earlier)

    private fun errorsOf(block: () -> Unit): List<String> =
        catchThrowableOfType(PlaceInvalidException::class.java) { block() }.fieldErrors.map { "${it.field}:${it.code}" }

    private fun updateErrors(
        current: PlaceContent,
        changes: PlaceChanges,
        editing: PlaceEditing = editing(),
    ) = errorsOf { editing.update(current, changes) }

    @Test
    @DisplayName("등록에서 상태를 생략하면 확인 정보가 없는 영업 중이고, 영업 중에도 확인 정보를 함께 보낼 수 있다")
    fun createsAsOperating() {
        assertThat(open.businessStatus).isEqualTo(BusinessStatus.OPERATING)
        assertThat(open.businessStatusSource).isNull()
        assertThat(open.businessStatusVerifiedAt).isNull()

        val verified = editing().create(creation.copy(businessStatusSource = Change("전화"), businessStatusVerifiedAt = Change(now)))
        assertThat(verified.businessStatusSource).isEqualTo("전화")
        assertThat(verified.businessStatusVerifiedAt).isEqualTo(now)
    }

    @Test
    @DisplayName("휴업·폐업 등록에는 출처와 확인 시각이 모두 필요하고, 한쪽만 보내면 빠진 쪽이 오류다")
    fun requiresVerificationOnCreate() {
        listOf(BusinessStatus.TEMPORARILY_CLOSED, BusinessStatus.CLOSED).forEach { status ->
            assertThat(errorsOf { editing().create(creation.copy(businessStatus = status)) })
                .containsExactly("businessStatusSource:REQUIRED", "businessStatusVerifiedAt:REQUIRED")
        }
        assertThat(errorsOf { editing().create(creation.copy(businessStatusSource = Change("전화"))) })
            .containsExactly("businessStatusVerifiedAt:REQUIRED")
        assertThat(errorsOf { editing().create(creation.copy(businessStatusVerifiedAt = Change(earlier))) })
            .containsExactly("businessStatusSource:REQUIRED")
    }

    @Test
    @DisplayName("확인 시각은 현재 시각까지만 허용한다")
    fun rejectsFutureVerification() {
        val changes = PlaceChanges(businessStatusSource = Change("전화"))
        assertThat(updateErrors(open, changes.copy(businessStatusVerifiedAt = Change(now.plusNanos(1000)))))
            .containsExactly("businessStatusVerifiedAt:UNSUPPORTED_VALUE")
        assertThat(editing().update(open, changes.copy(businessStatusVerifiedAt = Change(now))).businessStatusVerifiedAt).isEqualTo(now)
    }

    @Test
    @DisplayName("상태를 바꾸면 저장된 확인 정보로 채우지 않고 새 확인 정보를 요구한다")
    fun requiresNewVerificationForNewStatus() {
        assertThat(updateErrors(closed, PlaceChanges(businessStatus = BusinessStatus.OPERATING)))
            .containsExactly("businessStatusSource:REQUIRED", "businessStatusVerifiedAt:REQUIRED")
        assertThat(updateErrors(closed, PlaceChanges(businessStatus = BusinessStatus.OPERATING, businessStatusSource = Change("전화"))))
            .containsExactly("businessStatusVerifiedAt:REQUIRED")
    }

    @Test
    @DisplayName("상태와 확인 정보를 생략하거나 같은 상태만 보내면 기존 값을 유지하고, 있는 확인 정보를 null로 지울 수는 없다")
    fun keepsStatus() {
        assertThat(editing().update(closed, PlaceChanges())).isEqualTo(closed)
        assertThat(editing().update(closed, PlaceChanges(businessStatus = BusinessStatus.CLOSED))).isEqualTo(closed)
        val nulls = PlaceChanges(businessStatusSource = Change(null), businessStatusVerifiedAt = Change(null))
        assertThat(editing().update(open, nulls)).isEqualTo(open)
        assertThat(updateErrors(closed, nulls)).containsExactly("businessStatusSource:REQUIRED", "businessStatusVerifiedAt:REQUIRED")
    }

    @Test
    @DisplayName("확인 시각은 자르기 전 값으로 현재 시각과 비교하고, 저장할 값만 마이크로초로 자른다")
    fun comparesVerificationBeforeTruncation() {
        val precise = PlaceEditing(setOf("cafe"), emptySet(), now.plusNanos(500))
        val changes = PlaceChanges(businessStatusSource = Change("전화"))
        assertThat(updateErrors(open, changes.copy(businessStatusVerifiedAt = Change(now.plusNanos(501))), precise))
            .containsExactly("businessStatusVerifiedAt:UNSUPPORTED_VALUE")

        val same = PlaceEditing(setOf("cafe"), emptySet(), now.plusNanos(500))
        val updated = same.update(open, changes.copy(businessStatusVerifiedAt = Change(now.plusNanos(500))))
        assertThat(updated.businessStatusVerifiedAt).isEqualTo(now)
    }

    @Test
    @DisplayName("개업일과 출처는 저장된 값으로 채우지 않고, 바꾸거나 비울 때 둘 다 보내야 한다")
    fun pairsOpening() {
        val date = Change(LocalDate.of(2020, 1, 2))
        val source = Change("간판")
        assertThat(updateErrors(open, PlaceChanges(openedOn = date))).containsExactly("openingSource:REQUIRED")
        assertThat(updateErrors(open, PlaceChanges(openingSource = source))).containsExactly("openedOn:REQUIRED")
        assertThat(errorsOf { editing().create(creation.copy(openedOn = date, openingSource = Change(null))) })
            .containsExactly("openingSource:REQUIRED")

        val opened = editing().update(open, PlaceChanges(openedOn = date, openingSource = source))
        assertThat(opened.openedOn).isEqualTo(LocalDate.of(2020, 1, 2))
        assertThat(opened.openingSource).isEqualTo("간판")
        assertThat(editing().update(opened, PlaceChanges())).isEqualTo(opened)
        assertThat(
            updateErrors(opened, PlaceChanges(openedOn = Change(LocalDate.of(2021, 1, 2)))),
        ).containsExactly("openingSource:REQUIRED")
        assertThat(updateErrors(opened, PlaceChanges(openingSource = Change("전화")))).containsExactly("openedOn:REQUIRED")
        assertThat(updateErrors(opened, PlaceChanges(openingSource = Change(null)))).containsExactly("openedOn:REQUIRED")
        assertThat(updateErrors(opened, PlaceChanges(openedOn = date, openingSource = Change(null))))
            .containsExactly("openingSource:REQUIRED")
        assertThat(editing().update(opened, PlaceChanges(openedOn = Change(null), openingSource = Change(null)))).isEqualTo(open)
        assertThat(editing().update(open, PlaceChanges(openedOn = Change(null)))).isEqualTo(open)
    }

    @Test
    @DisplayName("대표 카테고리는 결과 목록에 있어야 한다")
    fun primaryMustBeListed() {
        assertThat(errorsOf { editing().create(creation.copy(primaryCategoryCode = "bar")) })
            .containsExactly("primaryCategoryCode:UNSUPPORTED_VALUE")
        assertThat(updateErrors(open, PlaceChanges(categoryCodes = setOf("bar")))).containsExactly("primaryCategoryCode:UNSUPPORTED_VALUE")
        assertThat(updateErrors(open, PlaceChanges(primaryCategoryCode = "bar"))).containsExactly("primaryCategoryCode:UNSUPPORTED_VALUE")
    }

    @Test
    @DisplayName("비활성 분류는 새로 부여하거나 새 대표로 지정할 수 없지만, 이미 연결된 것은 남길 수 있다")
    fun keepsOnlyLinkedInactive() {
        val current = open.copy(categoryCodes = setOf("cafe", "old"), labelCodes = setOf("old_label"))
        val kept = PlaceChanges(categoryCodes = setOf("cafe", "old", "bar"), labelCodes = setOf("old_label", "quiet"))
        assertThat(editing().update(current, kept).categoryCodes).containsExactlyInAnyOrder("cafe", "old", "bar")
        assertThat(updateErrors(current, PlaceChanges(primaryCategoryCode = "old")))
            .containsExactly("primaryCategoryCode:UNSUPPORTED_VALUE")
        assertThat(updateErrors(open, kept)).containsExactly("categoryCodes:UNSUPPORTED_VALUE", "labelCodes:UNSUPPORTED_VALUE")
    }
}
