package com.plasurf.adminapi.taxonomy.application.port.inbound

import com.plasurf.adminapi.shared.auth.AuthenticatedAdmin
import com.plasurf.adminapi.shared.page.PageLimit
import com.plasurf.adminapi.shared.page.PageSlice
import com.plasurf.adminapi.taxonomy.domain.CategoryIcon
import com.plasurf.adminapi.taxonomy.domain.TaxonomyCode

/** `GET /place-categories`. `sortOrder`, `code`(코드 포인트 순) 오름차순. */
interface ListPlaceCategoriesUseCase {
    suspend fun list(query: ListPlaceCategoriesQuery): PageSlice<PlaceCategoryResult, PlaceCategoryPosition>
}

/** `POST /place-categories`. 같은 코드가 있으면(비활성 포함) `409 CODE_DUPLICATE`. */
interface CreatePlaceCategoryUseCase {
    suspend fun create(command: CreatePlaceCategoryCommand): PlaceCategoryResult
}

/** `PATCH /place-categories/{categoryCode}`. 대표로 쓰는 장소가 있으면 비활성화는 `409 CATEGORY_STILL_PRIMARY`. */
interface UpdatePlaceCategoryUseCase {
    suspend fun update(command: UpdatePlaceCategoryCommand): PlaceCategoryResult
}

/** 카테고리 목록의 정렬 위치. 이 위치 "다음"부터 읽는다. */
data class PlaceCategoryPosition(
    val sortOrder: Int,
    val code: String,
)

data class ListPlaceCategoriesQuery(
    val actor: AuthenticatedAdmin,
    val after: PlaceCategoryPosition?,
    val limit: PageLimit,
)

data class CreatePlaceCategoryCommand(
    val actor: AuthenticatedAdmin,
    val code: TaxonomyCode,
    val name: String,
    val description: String?,
    val icon: CategoryIcon,
    val sortOrder: Int,
    val active: Boolean,
)

/**
 * `null`인 필드는 요청에서 생략한 것이고 기존 값을 유지한다. 설명만 `null` 값으로 비울 수 있고([DescriptionChange]), 다른 필드의
 * `null` 값은 계약이 허용하지 않아 어댑터가 먼저 거절한다.
 */
data class UpdatePlaceCategoryCommand(
    val actor: AuthenticatedAdmin,
    val code: TaxonomyCode,
    val name: String?,
    val description: DescriptionChange?,
    val icon: CategoryIcon?,
    val sortOrder: Int?,
    val active: Boolean?,
)

data class PlaceCategoryResult(
    val code: String,
    val name: String,
    val description: String?,
    val active: Boolean,
    val sortOrder: Int,
    val iconCode: String,
    val placeCount: Long,
    val primaryPlaceCount: Long,
)
