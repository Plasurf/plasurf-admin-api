package com.plasurf.adminapi.place.adapter.outbound.persistence

import com.plasurf.adminapi.place.application.port.inbound.PlaceFilter
import com.plasurf.adminapi.place.application.port.inbound.PlacePosition
import com.plasurf.adminapi.place.application.port.outbound.LoadPlacesPort
import com.plasurf.adminapi.place.domain.BusinessStatus
import com.plasurf.adminapi.place.domain.GeoPosition
import com.plasurf.adminapi.place.domain.PlaceCategoryRef
import com.plasurf.adminapi.place.domain.PlaceDetail
import com.plasurf.adminapi.place.domain.PlaceLabelRef
import com.plasurf.adminapi.place.domain.PlaceOverview
import com.plasurf.adminapi.place.domain.PlacePhoto
import com.plasurf.adminapi.place.domain.PlaceRegion
import com.plasurf.adminapi.shared.persistence.exposed.CodePointOrder
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.core.stringParam
import org.jetbrains.exposed.v1.r2dbc.select
import org.jetbrains.exposed.v1.r2dbc.selectAll
import org.springframework.stereotype.Component
import java.util.UUID

/** 장소 읽기. 호출하는 유스케이스가 연 트랜잭션 안에서 돈다. */
@Component
class PlacePersistenceAdapter : LoadPlacesPort {
    private val name = CodePointOrder(PlacesTable.name)

    override suspend fun findPage(
        filter: PlaceFilter,
        after: PlacePosition?,
        count: Int,
    ): List<PlaceOverview> {
        val conditions =
            listOfNotNull(
                filter.text?.let { ContainsPlaceName(PlacesTable.name, it) or ContainsText(PlacesTable.roadAddress, it) },
                filter.businessStatus?.let { PlacesTable.businessStatus eq it.name },
                filter.primaryCategoryCode?.let { CategoryRefsTable.code eq it },
                after?.let(::isAfter),
            )
        return placesWithPrimaryCategory
            .selectAll()
            .where(conditions.fold(Op.TRUE as Op<Boolean>) { all, condition -> all and condition })
            .orderBy(name to SortOrder.ASC, PlacesTable.id to SortOrder.ASC)
            .limit(count)
            .toList()
            .map { it.toOverview(primaryCategory = it.toCategoryRef()) }
    }

    // name >= ? 를 따로 걸어 두면 idx_places_name_order(plasurf-infra V16)를 이 위치부터 읽는다. OR 조건만으로는 처음부터 읽는다.
    private fun isAfter(position: PlacePosition): Op<Boolean> {
        val last = stringParam(position.name)
        return (name greaterEq last) and ((name greater last) or (PlacesTable.id greater position.id))
    }

    override suspend fun primaryPhotoKeysOf(placeIds: Collection<UUID>): Map<UUID, String> {
        if (placeIds.isEmpty()) return emptyMap()
        return PlacePhotosTable
            .select(PlacePhotosTable.placeId, PlacePhotosTable.storageKey)
            .where { (PlacePhotosTable.placeId inList placeIds) and (PlacePhotosTable.position eq PRIMARY_PHOTO_POSITION) }
            .toList()
            .associate { it[PlacePhotosTable.placeId] to it[PlacePhotosTable.storageKey] }
    }

    // 장소 행(편집 버전)을 가장 먼저 읽는다. 읽는 사이 수정되면 옛 버전과 새 연결이 섞일 수 있지만, 그 버전으로 보낸 수정은 409가
    // 되어 덮어쓰지 않는다. 순서를 바꾸면 새 버전과 옛 연결이 짝지어져 남의 수정을 되돌릴 수 있다.
    // 대표 카테고리는 장소 행이 아니라 카테고리 목록과 같은 문장에서 고른다. 문장이 나뉘면 그 사이 대표가 바뀔 때 목록에 없는
    // 대표가 나간다(plasurf-docs design/api/places-and-records.md "장소 응답 형식": `categories`는 대표를 포함한다).
    override suspend fun detailOf(placeId: UUID): PlaceDetail? {
        val row =
            PlacesTable
                .selectAll()
                .where { PlacesTable.id eq placeId }
                .firstOrNull() ?: return null
        val categories = categoryRowsOf(placeId)
        return PlaceDetail(
            overview = row.toOverview(primaryCategory = categories.first { it[CategoryLinksTable.isPrimary] }.toCategoryRef()),
            description = row[PlacesTable.description],
            locationDetail = row[PlacesTable.detailLocation],
            categories = categories.map { it.toCategoryRef() },
            labels = labelsOf(placeId),
            photos = linkedPhotosOf(placeId),
            version = row[PlacesTable.editVersion],
            updatedAt = row[PlacesTable.updatedAt].toInstant(),
            businessStatusSource = row[PlacesTable.businessStatusSource],
            openedOn = row[PlacesTable.openedOn],
            openingSource = row[PlacesTable.openingSource],
        )
    }

    private suspend fun categoryRowsOf(placeId: UUID): List<ResultRow> =
        CategoryLinksTable
            .join(CategoryRefsTable, JoinType.INNER, CategoryLinksTable.categoryId, CategoryRefsTable.id)
            .select(CategoryRefsTable.code, CategoryRefsTable.name, CategoryRefsTable.iconCode, CategoryLinksTable.isPrimary)
            .where { CategoryLinksTable.placeId eq placeId }
            .orderBy(CategoryRefsTable.sortOrder to SortOrder.ASC, CodePointOrder(CategoryRefsTable.code) to SortOrder.ASC)
            .toList()

    private suspend fun labelsOf(placeId: UUID): List<PlaceLabelRef> =
        LabelLinksTable
            .join(LabelRefsTable, JoinType.INNER, LabelLinksTable.labelId, LabelRefsTable.id)
            .select(LabelRefsTable.code, LabelRefsTable.name)
            .where { LabelLinksTable.placeId eq placeId }
            .orderBy(CodePointOrder(LabelRefsTable.code) to SortOrder.ASC)
            .toList()
            .map { PlaceLabelRef(it[LabelRefsTable.code], it[LabelRefsTable.name]) }

    private fun ResultRow.toOverview(primaryCategory: PlaceCategoryRef) =
        PlaceOverview(
            id = this[PlacesTable.id],
            name = this[PlacesTable.name],
            roadAddress = this[PlacesTable.roadAddress],
            lotAddress = this[PlacesTable.lotAddress],
            region = PlaceRegion.of(this[PlacesTable.sido], this[PlacesTable.sigungu], this[PlacesTable.eupmyeondong]),
            position = GeoPosition(this[PlacesTable.latitude], this[PlacesTable.longitude]),
            primaryCategory = primaryCategory,
            businessStatus = BusinessStatus.valueOf(this[PlacesTable.businessStatus]),
            businessStatusVerifiedAt = this[PlacesTable.businessStatusVerifiedAt]?.toInstant(),
        )

    private fun ResultRow.toCategoryRef() =
        PlaceCategoryRef(this[CategoryRefsTable.code], this[CategoryRefsTable.name], this[CategoryRefsTable.iconCode])

    private companion object {
        const val PRIMARY_PHOTO_POSITION: Short = 1

        // 모든 장소에는 대표 카테고리가 하나 있다(plasurf-docs design/data-model.md `place_category_assignments`).
        val placesWithPrimaryCategory =
            PlacesTable
                .join(CategoryLinksTable, JoinType.INNER, PlacesTable.id, CategoryLinksTable.placeId) {
                    CategoryLinksTable.isPrimary eq true
                }.join(CategoryRefsTable, JoinType.INNER, CategoryLinksTable.categoryId, CategoryRefsTable.id)
    }
}

/** 장소에 연결된 사진. 표시 순서대로다. */
internal suspend fun linkedPhotosOf(placeId: UUID): List<PlacePhoto> =
    PlacePhotosTable
        .selectAll()
        .where { PlacePhotosTable.placeId eq placeId }
        .orderBy(PlacePhotosTable.position to SortOrder.ASC)
        .toList()
        .map { PlacePhoto(it[PlacePhotosTable.id], it[PlacePhotosTable.storageKey], it[PlacePhotosTable.photoSource]) }
