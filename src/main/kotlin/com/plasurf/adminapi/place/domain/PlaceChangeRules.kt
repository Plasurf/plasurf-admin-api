package com.plasurf.adminapi.place.domain

import com.plasurf.adminapi.shared.error.FieldError
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 요청 본문만으로 판단할 수 있는 규칙. 근거: plasurf-docs design/api/admin.md "공용 장소 수정"의 오류 순서,
 * "장소 등록·수정 입력과 응답"
 *
 * 장소를 찾고 편집 버전을 비교하기 전에 검사한다. 저장된 값이 있어야 알 수 있는 규칙은 [PlaceEditing]이 한다.
 */
object PlaceChangeRules {
    private val KOREA: ZoneId = ZoneId.of("Asia/Seoul")

    /** @param now 확인 시각과 개업일이 미래인지 판정하는 현재 시각. 자르지 않은 값이다 */
    fun check(
        changes: PlaceChanges,
        now: Instant,
    ) {
        val errors = verificationErrors(changes, now) + openingErrors(changes, now) + primaryCategoryErrors(changes)
        if (errors.isNotEmpty()) throw PlaceInvalidException(errors)
    }

    /**
     * 출처와 확인 시각은 한쪽만 보낼 수 없고, 휴업·폐업을 보내면서 둘 다 비울 수 없다.
     *
     * 휴업·폐업을 보내면서 한쪽만 비우고 다른 쪽을 생략한 요청은 여기서 판단하지 않는다. 생략한 쪽도 필요한지는 상태가 실제로
     * 바뀌는지에 달려 있어 [PlaceEditing]이 알린다.
     */
    private fun verificationErrors(
        changes: PlaceChanges,
        now: Instant,
    ): List<FieldError> {
        val source = changes.businessStatusSource
        val verifiedAt = changes.businessStatusVerifiedAt
        val closing = changes.businessStatus != null && changes.businessStatus != BusinessStatus.OPERATING
        val clearsBoth = closing && source.clears() && verifiedAt.clears()
        return listOfNotNull(
            required("businessStatusSource").takeIf { clearsBoth || source.missingBeside(verifiedAt) },
            required("businessStatusVerifiedAt").takeIf { clearsBoth || verifiedAt.missingBeside(source) },
            unsupported("businessStatusVerifiedAt").takeIf { verifiedAt?.value?.isAfter(now) == true },
        )
    }

    /** 개업일은 한국 날짜로 오늘까지만 받는다. 한쪽을 비우면서 다른 쪽을 보내면 저장된 값과 관계없이 한쪽만 남는다. */
    private fun openingErrors(
        changes: PlaceChanges,
        now: Instant,
    ): List<FieldError> {
        val openedOn = changes.openedOn
        val source = changes.openingSource
        return listOfNotNull(
            unsupported("openedOn").takeIf { openedOn?.value?.isAfter(LocalDate.ofInstant(now, KOREA)) == true },
            required("openedOn").takeIf { openedOn.clears() && source?.value != null },
            required("openingSource").takeIf { source.clears() && openedOn?.value != null },
        )
    }

    private fun primaryCategoryErrors(changes: PlaceChanges): List<FieldError> {
        val codes = changes.categoryCodes ?: return emptyList()
        val primary = changes.primaryCategoryCode ?: return emptyList()
        return if (primary in codes) emptyList() else listOf(unsupported("primaryCategoryCode"))
    }

    private fun Change<*>?.missingBeside(other: Change<*>?): Boolean = this?.value == null && other?.value != null

    private fun Change<*>?.clears(): Boolean = this != null && value == null

    private fun required(field: String) = FieldError(field, "REQUIRED")

    private fun unsupported(field: String) = FieldError(field, "UNSUPPORTED_VALUE")
}
