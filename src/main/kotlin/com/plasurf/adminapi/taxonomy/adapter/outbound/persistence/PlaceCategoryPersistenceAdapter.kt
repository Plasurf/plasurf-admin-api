package com.plasurf.adminapi.taxonomy.adapter.outbound.persistence

import com.plasurf.adminapi.shared.persistence.exposed.CodePointOrder
import com.plasurf.adminapi.shared.time.toUtcOffset
import com.plasurf.adminapi.taxonomy.application.port.inbound.PlaceCategoryPosition
import com.plasurf.adminapi.taxonomy.application.port.outbound.PlaceCategoriesPort
import com.plasurf.adminapi.taxonomy.domain.PlaceCategory
import com.plasurf.adminapi.taxonomy.domain.TaxonomyUsage
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.count
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.core.stringParam
import org.jetbrains.exposed.v1.r2dbc.insertIgnore
import org.jetbrains.exposed.v1.r2dbc.select
import org.jetbrains.exposed.v1.r2dbc.selectAll
import org.jetbrains.exposed.v1.r2dbc.update
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.UUID

/** 카테고리 읽기·쓰기. 호출하는 유스케이스가 연 트랜잭션 안에서 돈다. */
@Component
class PlaceCategoryPersistenceAdapter : PlaceCategoriesPort {
    override suspend fun findPage(
        after: PlaceCategoryPosition?,
        count: Int,
    ): List<PlaceCategory> {
        val code = CodePointOrder(PlaceCategoriesTable.code)
        val condition: Op<Boolean> =
            after?.let {
                (PlaceCategoriesTable.sortOrder greater it.sortOrder) or
                    ((PlaceCategoriesTable.sortOrder eq it.sortOrder) and (code greater stringParam(it.code)))
            } ?: Op.TRUE
        return PlaceCategoriesTable
            .selectAll()
            .where(condition)
            .orderBy(PlaceCategoriesTable.sortOrder to SortOrder.ASC, code to SortOrder.ASC)
            .limit(count)
            .toList()
            .map { it.toCategory() }
    }

    // 연결 PK가 (place_id, category_id)라 행 수가 곧 고유 장소 수다. 장소 상태(폐업·휴업)와 관계없이 센다.
    override suspend fun usageOf(categoryIds: Collection<UUID>): Map<UUID, TaxonomyUsage> {
        if (categoryIds.isEmpty()) return emptyMap()
        val places = PlaceCategoryAssignmentsTable.placeId.count()
        return PlaceCategoryAssignmentsTable
            .select(PlaceCategoryAssignmentsTable.categoryId, PlaceCategoryAssignmentsTable.isPrimary, places)
            .where { PlaceCategoryAssignmentsTable.categoryId inList categoryIds }
            .groupBy(PlaceCategoryAssignmentsTable.categoryId, PlaceCategoryAssignmentsTable.isPrimary)
            .toList()
            .groupBy { it[PlaceCategoryAssignmentsTable.categoryId] }
            .mapValues { (_, rows) ->
                TaxonomyUsage(
                    placeCount = rows.sumOf { it[places] },
                    primaryPlaceCount = rows.filter { it[PlaceCategoryAssignmentsTable.isPrimary] }.sumOf { it[places] },
                )
            }
    }

    // code UNIQUE(plasurf-infra V8)에 걸리면 넣지 않는다. 먼저 읽고 넣으면 동시 등록 한쪽이 500이 된다.
    override suspend fun insert(
        category: PlaceCategory,
        at: Instant,
    ): Boolean {
        val now = at.toUtcOffset()
        val statement =
            PlaceCategoriesTable.insertIgnore {
                it[id] = category.id
                it[code] = category.code
                it[name] = category.name
                it[description] = category.description
                it[iconCode] = category.iconCode
                it[sortOrder] = category.sortOrder
                it[active] = category.active
                it[createdAt] = now
                it[updatedAt] = now
            }
        return statement.insertedCount == 1
    }

    override suspend fun lockByCode(code: String): PlaceCategory? =
        PlaceCategoriesTable
            .selectAll()
            .where { PlaceCategoriesTable.code eq code }
            .forUpdate()
            .firstOrNull()
            ?.toCategory()

    override suspend fun countPrimaryPlaces(categoryId: UUID): Long {
        val places = PlaceCategoryAssignmentsTable.placeId.count()
        return PlaceCategoryAssignmentsTable
            .select(places)
            .where { (PlaceCategoryAssignmentsTable.categoryId eq categoryId) and (PlaceCategoryAssignmentsTable.isPrimary eq true) }
            .toList()
            .single()[places]
    }

    override suspend fun update(
        category: PlaceCategory,
        at: Instant,
    ) {
        val updated =
            PlaceCategoriesTable.update({ PlaceCategoriesTable.id eq category.id }) {
                it[name] = category.name
                it[description] = category.description
                it[iconCode] = category.iconCode
                it[sortOrder] = category.sortOrder
                it[active] = category.active
                it[updatedAt] = at.toUtcOffset()
            }
        // 잠근 채 방금 읽은 행이라 없을 수 없다. 어긋나면 커밋하지 않고 실패한다.
        check(updated == 1) { "카테고리 ${category.id} 를 갱신하지 못함" }
    }

    private fun ResultRow.toCategory() =
        PlaceCategory(
            id = this[PlaceCategoriesTable.id],
            code = this[PlaceCategoriesTable.code],
            name = this[PlaceCategoriesTable.name],
            description = this[PlaceCategoriesTable.description],
            iconCode = this[PlaceCategoriesTable.iconCode],
            sortOrder = this[PlaceCategoriesTable.sortOrder],
            active = this[PlaceCategoriesTable.active],
        )
}
