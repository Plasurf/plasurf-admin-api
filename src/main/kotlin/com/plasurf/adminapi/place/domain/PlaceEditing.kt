package com.plasurf.adminapi.place.domain

import com.plasurf.adminapi.shared.error.FieldError
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * 요청한 값을 현재 장소에 적용한 결과를 정한다. 근거: plasurf-docs design/api/admin.md "장소 등록·수정 입력과 응답",
 * design/data-model.md `places`
 *
 * 여러 필드나 현재 값을 함께 봐야 하는 규칙만 다룬다. 어긴 규칙은 모두 모아 [PlaceInvalidException] 하나로 던진다.
 * CONTRACT-GAP(#101): 이 규칙들의 필드별 오류 코드가 계약에 없어 공통 필드 코드에서 골랐다.
 *
 * @param activeCategoryCodes 요청한 카테고리 중 지금 활성인 코드
 * @param activeLabelCodes 요청한 레이블 중 지금 활성인 코드
 * @param now 확인 시각이 미래인지 판정하는 현재 시각. 자르지 않은 값이다
 */
class PlaceEditing(
    private val activeCategoryCodes: Set<String>,
    private val activeLabelCodes: Set<String>,
    private val now: Instant,
) {
    private val errors = mutableListOf<FieldError>()

    /** 새 장소의 값. 이름·좌표·카테고리·대표 카테고리는 입력 검사에서 이미 있는 것을 확인했다. */
    fun create(changes: PlaceChanges): PlaceContent =
        apply(
            current = null,
            changes = changes,
            name = requireNotNull(changes.name),
            position = requireNotNull(changes.position),
            categoryCodes = requireNotNull(changes.categoryCodes),
            primaryCategoryCode = requireNotNull(changes.primaryCategoryCode),
        )

    fun update(
        current: PlaceContent,
        changes: PlaceChanges,
    ): PlaceContent =
        apply(
            current = current,
            changes = changes,
            name = changes.name ?: current.name,
            position = changes.position ?: current.position,
            categoryCodes = changes.categoryCodes ?: current.categoryCodes,
            primaryCategoryCode = changes.primaryCategoryCode ?: current.primaryCategoryCode,
        )

    private fun apply(
        current: PlaceContent?,
        changes: PlaceChanges,
        name: String,
        position: GeoPosition,
        categoryCodes: Set<String>,
        primaryCategoryCode: String,
    ): PlaceContent {
        val labelCodes = changes.labelCodes ?: current?.labelCodes.orEmpty()
        checkCategories(current, categoryCodes, primaryCategoryCode)
        if (!activeLabelCodes.containsAll(labelCodes - current?.labelCodes.orEmpty())) invalid("labelCodes", "UNSUPPORTED_VALUE")
        val status = statusOf(current, changes)
        val opening = openingOf(current, changes)
        if (errors.isNotEmpty()) throw PlaceInvalidException(errors.toList())
        return PlaceContent(
            name = name,
            description = changes.description.orCurrent(current?.description),
            roadAddress = changes.roadAddress.orCurrent(current?.roadAddress),
            lotAddress = changes.lotAddress.orCurrent(current?.lotAddress),
            locationDetail = changes.locationDetail.orCurrent(current?.locationDetail),
            position = position,
            businessStatus = status.status,
            businessStatusSource = status.source,
            businessStatusVerifiedAt = status.verifiedAt,
            openedOn = opening.openedOn,
            openingSource = opening.source,
            categoryCodes = categoryCodes,
            primaryCategoryCode = primaryCategoryCode,
            labelCodes = labelCodes,
        )
    }

    /** 새로 부여하는 카테고리와 새로 지정하는 대표만 활성이어야 한다. 이미 연결된 비활성 카테고리는 남길 수 있다. */
    private fun checkCategories(
        current: PlaceContent?,
        codes: Set<String>,
        primary: String,
    ) {
        if (!activeCategoryCodes.containsAll(codes - current?.categoryCodes.orEmpty())) invalid("categoryCodes", "UNSUPPORTED_VALUE")
        val newPrimaryIsInactive = primary != current?.primaryCategoryCode && primary !in activeCategoryCodes
        if (primary !in codes || newPrimaryIsInactive) invalid("primaryCategoryCode", "UNSUPPORTED_VALUE")
    }

    /**
     * 영업 상태와 확인 정보. 상태를 바꾸거나 확인 정보를 갱신하면 이 요청에 출처와 확인 시각이 모두 있어야 한다. 저장된 값으로 채우지
     * 않는다. 새 상태가 옛 확인 정보를 근거로 삼은 것처럼 남기 때문이다.
     */
    private fun statusOf(
        current: PlaceContent?,
        changes: PlaceChanges,
    ): StatusInfo {
        val status = changes.businessStatus ?: current?.businessStatus ?: BusinessStatus.OPERATING
        val source = changes.businessStatusSource?.value
        val verifiedAt = changes.businessStatusVerifiedAt?.value
        if (source == null && verifiedAt == null) {
            if (current == null && status == BusinessStatus.OPERATING) return StatusInfo(status, null, null)
            if (current != null && keepsStatus(current, changes, status)) {
                return StatusInfo(status, current.businessStatusSource, current.businessStatusVerifiedAt)
            }
        }
        if (source == null) invalid("businessStatusSource", "REQUIRED")
        when {
            verifiedAt == null -> invalid("businessStatusVerifiedAt", "REQUIRED")
            verifiedAt > now -> invalid("businessStatusVerifiedAt", "UNSUPPORTED_VALUE")
        }
        // DB 정밀도인 마이크로초로 자른다. 자르지 않으면 DB가 반올림해 미래 시각이 될 수 있다. 비교는 자르기 전 값으로 했다.
        return StatusInfo(status, source, verifiedAt?.truncatedTo(ChronoUnit.MICROS))
    }

    /**
     * 개업일과 출처. 바꾸거나 비우려면 이 요청에 둘 다 있어야 한다. 한쪽을 저장된 값으로 채우면 옛 날짜의 출처가 새 날짜의 근거로 남는다.
     * 저장된 값이 없으면 한쪽만 `null`로 보내도 바꾸는 것이 없으므로 받는다.
     */
    private fun openingOf(
        current: PlaceContent?,
        changes: PlaceChanges,
    ): Opening {
        val openedOn = changes.openedOn
        val source = changes.openingSource
        val stored = Opening(current?.openedOn, current?.openingSource)
        if (openedOn == null && source == null) return stored
        val clearing = openedOn?.value == null && source?.value == null
        val needsBoth = !clearing || stored.openedOn != null || stored.source != null
        if (needsBoth) {
            if (openedOn == null || (openedOn.value == null && !clearing)) invalid("openedOn", "REQUIRED")
            if (source == null || (source.value == null && !clearing)) invalid("openingSource", "REQUIRED")
        }
        return Opening(openedOn?.value, source?.value)
    }

    /** 상태가 그대로이고 확인 정보도 건드리지 않는가. 이미 비어 있는 확인 정보에 `null`을 다시 보낸 것도 그대로 둔 것으로 본다. */
    private fun keepsStatus(
        current: PlaceContent,
        changes: PlaceChanges,
        status: BusinessStatus,
    ): Boolean =
        status == current.businessStatus &&
            (changes.businessStatusSource == null || current.businessStatusSource == null) &&
            (changes.businessStatusVerifiedAt == null || current.businessStatusVerifiedAt == null)

    private fun invalid(
        field: String,
        code: String,
    ) {
        errors += FieldError(field, code)
    }

    private fun <T : Any> Change<T>?.orCurrent(current: T?): T? = if (this == null) current else value

    private class StatusInfo(
        val status: BusinessStatus,
        val source: String?,
        val verifiedAt: Instant?,
    )

    private class Opening(
        val openedOn: LocalDate?,
        val source: String?,
    )
}
