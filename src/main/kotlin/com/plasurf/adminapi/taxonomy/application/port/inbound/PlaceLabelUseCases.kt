package com.plasurf.adminapi.taxonomy.application.port.inbound

import com.plasurf.adminapi.shared.auth.AuthenticatedAdmin
import com.plasurf.adminapi.shared.page.PageLimit
import com.plasurf.adminapi.shared.page.PageSlice
import com.plasurf.adminapi.taxonomy.domain.LabelType
import com.plasurf.adminapi.taxonomy.domain.TaxonomyCode

/** `GET /place-labels`. */
interface ListPlaceLabelsUseCase {
    suspend fun list(query: ListPlaceLabelsQuery): PageSlice<PlaceLabelResult, PlaceLabelPosition>
}

/** `POST /place-labels`. 같은 코드가 있으면(비활성 포함) `409 CODE_DUPLICATE`. */
interface CreatePlaceLabelUseCase {
    suspend fun create(command: CreatePlaceLabelCommand): PlaceLabelResult
}

/** `PATCH /place-labels/{labelCode}`. 비활성화해도 기존 연결은 유지한다. */
interface UpdatePlaceLabelUseCase {
    suspend fun update(command: UpdatePlaceLabelCommand): PlaceLabelResult
}

/** 레이블 목록의 정렬 위치. 이 위치 "다음"부터 읽는다. */
data class PlaceLabelPosition(
    val code: String,
)

data class ListPlaceLabelsQuery(
    val actor: AuthenticatedAdmin,
    val after: PlaceLabelPosition?,
    val limit: PageLimit,
)

data class CreatePlaceLabelCommand(
    val actor: AuthenticatedAdmin,
    val code: TaxonomyCode,
    val name: String,
    val description: String?,
    val type: LabelType,
    val active: Boolean,
)

/** `null`인 필드는 요청에서 생략한 것이고 기존 값을 유지한다. */
data class UpdatePlaceLabelCommand(
    val actor: AuthenticatedAdmin,
    val code: TaxonomyCode,
    val name: String?,
    val description: DescriptionChange?,
    val type: LabelType?,
    val active: Boolean?,
)

data class PlaceLabelResult(
    val code: String,
    val name: String,
    val description: String?,
    val type: String?,
    val active: Boolean,
    val placeCount: Long,
)
