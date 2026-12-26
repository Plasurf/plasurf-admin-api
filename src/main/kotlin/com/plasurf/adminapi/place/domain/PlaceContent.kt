package com.plasurf.adminapi.place.domain

import java.time.Instant
import java.time.LocalDate

/** 관리자가 편집하는 장소 값 전체. 이 값이 실제로 바뀔 때만 편집 버전을 올린다. */
data class PlaceContent(
    val name: String,
    val description: String?,
    val roadAddress: String?,
    val lotAddress: String?,
    val locationDetail: String?,
    val position: GeoPosition,
    val businessStatus: BusinessStatus,
    val businessStatusSource: String?,
    val businessStatusVerifiedAt: Instant?,
    val openedOn: LocalDate?,
    val openingSource: String?,
    val categoryCodes: Set<String>,
    val primaryCategoryCode: String,
    val labelCodes: Set<String>,
)

/** 비울 수 있는 필드의 변경. 변경 자체가 없으면(생략) 이 값 대신 `null`을 쓴다. [value]가 `null`이면 비우기다. */
data class Change<out T : Any>(
    val value: T?,
)

/** 요청에 담긴 장소 값. `null`은 요청에서 생략한 필드다. 필드 하나의 형식과 길이는 이미 검사했다. */
data class PlaceChanges(
    val name: String? = null,
    val description: Change<String>? = null,
    val roadAddress: Change<String>? = null,
    val lotAddress: Change<String>? = null,
    val locationDetail: Change<String>? = null,
    val position: GeoPosition? = null,
    val businessStatus: BusinessStatus? = null,
    val businessStatusSource: Change<String>? = null,
    val businessStatusVerifiedAt: Change<Instant>? = null,
    val openedOn: Change<LocalDate>? = null,
    val openingSource: Change<String>? = null,
    val categoryCodes: Set<String>? = null,
    val primaryCategoryCode: String? = null,
    val labelCodes: Set<String>? = null,
)
