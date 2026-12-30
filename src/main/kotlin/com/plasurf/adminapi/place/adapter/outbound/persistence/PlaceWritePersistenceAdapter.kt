package com.plasurf.adminapi.place.adapter.outbound.persistence

import com.plasurf.adminapi.place.application.port.outbound.LockedPlace
import com.plasurf.adminapi.place.application.port.outbound.SavePlacesPort
import com.plasurf.adminapi.place.domain.BusinessStatus
import com.plasurf.adminapi.place.domain.ConfirmedRegion
import com.plasurf.adminapi.place.domain.GeoPosition
import com.plasurf.adminapi.place.domain.PlaceContent
import com.plasurf.adminapi.shared.time.toUtcOffset
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.core.vendors.ForUpdateOption
import org.jetbrains.exposed.v1.r2dbc.deleteWhere
import org.jetbrains.exposed.v1.r2dbc.insert
import org.jetbrains.exposed.v1.r2dbc.select
import org.jetbrains.exposed.v1.r2dbc.selectAll
import org.jetbrains.exposed.v1.r2dbc.update
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.UUID

/** 장소 쓰기. 호출하는 유스케이스가 연 트랜잭션 안에서 돈다. */
@Component
class PlaceWritePersistenceAdapter : SavePlacesPort {
    // 장소 행을 먼저 잠그고 연결은 다음 문장에서 읽는다. 한 문장으로 조인하면 잠금을 기다린 뒤에도 연결은 기다리기 전 상태로 읽힌다.
    override suspend fun lock(placeId: UUID): LockedPlace? {
        val row =
            PlacesTable
                .selectAll()
                .where { PlacesTable.id eq placeId }
                .forUpdate()
                .firstOrNull() ?: return null
        val categories =
            CategoryLinksTable
                .join(CategoryRefsTable, JoinType.INNER, CategoryLinksTable.categoryId, CategoryRefsTable.id)
                .select(CategoryRefsTable.code, CategoryLinksTable.isPrimary)
                .where { CategoryLinksTable.placeId eq placeId }
                .toList()
        val labels =
            LabelLinksTable
                .join(LabelRefsTable, JoinType.INNER, LabelLinksTable.labelId, LabelRefsTable.id)
                .select(LabelRefsTable.code)
                .where { LabelLinksTable.placeId eq placeId }
                .toList()
        return LockedPlace(
            content =
                PlaceContent(
                    name = row[PlacesTable.name],
                    description = row[PlacesTable.description],
                    roadAddress = row[PlacesTable.roadAddress],
                    lotAddress = row[PlacesTable.lotAddress],
                    locationDetail = row[PlacesTable.detailLocation],
                    position = GeoPosition(row[PlacesTable.latitude], row[PlacesTable.longitude]),
                    businessStatus = BusinessStatus.valueOf(row[PlacesTable.businessStatus]),
                    businessStatusSource = row[PlacesTable.businessStatusSource],
                    businessStatusVerifiedAt = row[PlacesTable.businessStatusVerifiedAt]?.toInstant(),
                    openedOn = row[PlacesTable.openedOn],
                    openingSource = row[PlacesTable.openingSource],
                    categoryCodes = categories.map { it[CategoryRefsTable.code] }.toSet(),
                    primaryCategoryCode = categories.first { it[CategoryLinksTable.isPrimary] }[CategoryRefsTable.code],
                    labelCodes = labels.map { it[LabelRefsTable.code] }.toSet(),
                ),
            version = row[PlacesTable.editVersion],
            photos = linkedPhotosOf(placeId),
        )
    }

    // 공유 잠금이라 같은 분류를 쓰는 장소를 동시에 저장할 수 있고, 분류 수정의 FOR UPDATE와는 서로 기다린다.
    override suspend fun lockActiveCategories(codes: Set<String>): Set<String> {
        if (codes.isEmpty()) return emptySet()
        return CategoryRefsTable
            .select(CategoryRefsTable.id, CategoryRefsTable.code, CategoryRefsTable.active)
            .where { CategoryRefsTable.code inList codes }
            .orderBy(CategoryRefsTable.id to SortOrder.ASC)
            .forUpdate(ForUpdateOption.PostgreSQL.ForShare())
            .toList()
            .filter { it[CategoryRefsTable.active] }
            .map { it[CategoryRefsTable.code] }
            .toSet()
    }

    override suspend fun lockActiveLabels(codes: Set<String>): Set<String> {
        if (codes.isEmpty()) return emptySet()
        return LabelRefsTable
            .select(LabelRefsTable.id, LabelRefsTable.code, LabelRefsTable.active)
            .where { LabelRefsTable.code inList codes }
            .orderBy(LabelRefsTable.id to SortOrder.ASC)
            .forUpdate(ForUpdateOption.PostgreSQL.ForShare())
            .toList()
            .filter { it[LabelRefsTable.active] }
            .map { it[LabelRefsTable.code] }
            .toSet()
    }

    override suspend fun insert(
        placeId: UUID,
        content: PlaceContent,
        at: Instant,
    ) {
        PlacesTable.insert {
            it[id] = placeId
            write(it, content)
            it[adminLocationChangedAt] = at.toUtcOffset()
            it[editVersion] = 1
            it[createdAt] = at.toUtcOffset()
            it[updatedAt] = at.toUtcOffset()
        }
        linkCategories(placeId, content)
        linkLabels(placeId, content.labelCodes)
    }

    override suspend fun update(
        placeId: UUID,
        current: PlaceContent,
        updated: PlaceContent,
        at: Instant,
    ) {
        val count =
            PlacesTable.update({ PlacesTable.id eq placeId }) {
                write(it, updated)
                if (updated.position != current.position) {
                    it[sido] = null
                    it[sigungu] = null
                    it[sigunguCode] = null
                    it[eupmyeondong] = null
                    it[legalDongCode] = null
                    it[adminLocationChangedAt] = at.toUtcOffset()
                }
                it[editVersion] = editVersion + 1L
                it[updatedAt] = at.toUtcOffset()
            }
        // 잠근 채 방금 읽은 행이라 없을 수 없다. 어긋나면 커밋하지 않고 실패한다.
        check(count == 1) { "장소 $placeId 를 갱신하지 못함" }
        if (updated.categoryCodes != current.categoryCodes || updated.primaryCategoryCode != current.primaryCategoryCode) {
            // 대표는 장소마다 하나만 허용하는 인덱스가 있어, 모두 지우고 다시 넣어 옛 대표와 새 대표가 겹치지 않게 한다.
            CategoryLinksTable.deleteWhere { CategoryLinksTable.placeId eq placeId }
            linkCategories(placeId, updated)
        }
        if (updated.labelCodes != current.labelCodes) {
            LabelLinksTable.deleteWhere { LabelLinksTable.placeId eq placeId }
            linkLabels(placeId, updated.labelCodes)
        }
    }

    override suspend fun saveRegion(
        placeId: UUID,
        position: GeoPosition,
        region: ConfirmedRegion,
    ): Boolean =
        PlacesTable.update({
            (PlacesTable.id eq placeId) and
                (PlacesTable.latitude eq position.latitude) and
                (PlacesTable.longitude eq position.longitude)
        }) {
            it[sido] = region.names?.sido
            it[sigungu] = region.names?.sigungu
            it[sigunguCode] = region.sigunguCode
            it[eupmyeondong] = region.names?.eupmyeondong
        } == 1

    private fun PlacesTable.write(
        statement: UpdateBuilder<*>,
        content: PlaceContent,
    ) {
        statement[name] = content.name
        statement[description] = content.description
        statement[roadAddress] = content.roadAddress
        statement[lotAddress] = content.lotAddress
        statement[detailLocation] = content.locationDetail
        statement[latitude] = content.position.latitude
        statement[longitude] = content.position.longitude
        statement[businessStatus] = content.businessStatus.name
        statement[businessStatusSource] = content.businessStatusSource
        statement[businessStatusVerifiedAt] = content.businessStatusVerifiedAt?.toUtcOffset()
        statement[openedOn] = content.openedOn
        statement[openingSource] = content.openingSource
    }

    private suspend fun linkCategories(
        placeId: UUID,
        content: PlaceContent,
    ) {
        val ids =
            CategoryRefsTable
                .select(CategoryRefsTable.id, CategoryRefsTable.code)
                .where { CategoryRefsTable.code inList content.categoryCodes }
                .toList()
                .associate { it[CategoryRefsTable.code] to it[CategoryRefsTable.id] }
        content.categoryCodes.forEach { code ->
            CategoryLinksTable.insert {
                it[CategoryLinksTable.placeId] = placeId
                it[categoryId] = ids.getValue(code)
                it[isPrimary] = code == content.primaryCategoryCode
            }
        }
    }

    private suspend fun linkLabels(
        placeId: UUID,
        codes: Set<String>,
    ) {
        if (codes.isEmpty()) return
        val ids =
            LabelRefsTable
                .select(LabelRefsTable.id, LabelRefsTable.code)
                .where { LabelRefsTable.code inList codes }
                .toList()
                .associate { it[LabelRefsTable.code] to it[LabelRefsTable.id] }
        codes.forEach { code ->
            LabelLinksTable.insert {
                it[LabelLinksTable.placeId] = placeId
                it[labelId] = ids.getValue(code)
            }
        }
    }
}
