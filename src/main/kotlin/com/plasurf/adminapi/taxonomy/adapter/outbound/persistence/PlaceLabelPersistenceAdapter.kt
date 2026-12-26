package com.plasurf.adminapi.taxonomy.adapter.outbound.persistence

import com.plasurf.adminapi.shared.persistence.exposed.CodePointOrder
import com.plasurf.adminapi.shared.time.toUtcOffset
import com.plasurf.adminapi.taxonomy.application.port.inbound.PlaceLabelPosition
import com.plasurf.adminapi.taxonomy.application.port.outbound.PlaceLabelsPort
import com.plasurf.adminapi.taxonomy.domain.PlaceLabel
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.count
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.stringParam
import org.jetbrains.exposed.v1.r2dbc.insertIgnore
import org.jetbrains.exposed.v1.r2dbc.select
import org.jetbrains.exposed.v1.r2dbc.selectAll
import org.jetbrains.exposed.v1.r2dbc.update
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.UUID

/** 레이블 읽기·쓰기. 호출하는 유스케이스가 연 트랜잭션 안에서 돈다. */
@Component
class PlaceLabelPersistenceAdapter : PlaceLabelsPort {
    // code 오름차순(design/api/admin.md "레이블 목록 조회"). 비교는 DB 정렬 규칙이 아니라 코드 포인트 순이다.
    override suspend fun findPage(
        after: PlaceLabelPosition?,
        count: Int,
    ): List<PlaceLabel> {
        val code = CodePointOrder(PlaceLabelsTable.code)
        val condition: Op<Boolean> = after?.let { code greater stringParam(it.code) } ?: Op.TRUE
        return PlaceLabelsTable
            .selectAll()
            .where(condition)
            .orderBy(code to SortOrder.ASC)
            .limit(count)
            .toList()
            .map { it.toLabel() }
    }

    // 연결 PK가 (place_id, label_id)라 행 수가 곧 고유 장소 수다. 장소 상태(폐업·휴업)와 관계없이 센다.
    override suspend fun placeCountsOf(labelIds: Collection<UUID>): Map<UUID, Long> {
        if (labelIds.isEmpty()) return emptyMap()
        val places = PlaceLabelAssignmentsTable.placeId.count()
        return PlaceLabelAssignmentsTable
            .select(PlaceLabelAssignmentsTable.labelId, places)
            .where { PlaceLabelAssignmentsTable.labelId inList labelIds }
            .groupBy(PlaceLabelAssignmentsTable.labelId)
            .toList()
            .associate { it[PlaceLabelAssignmentsTable.labelId] to it[places] }
    }

    // code UNIQUE(plasurf-infra V8)에 걸리면 넣지 않는다. 먼저 읽고 넣으면 동시 등록 한쪽이 500이 된다.
    override suspend fun insert(
        label: PlaceLabel,
        at: Instant,
    ): Boolean {
        val now = at.toUtcOffset()
        val statement =
            PlaceLabelsTable.insertIgnore {
                it[id] = label.id
                it[code] = label.code
                it[name] = label.name
                it[description] = label.description
                it[type] = label.type
                it[active] = label.active
                it[createdAt] = now
                it[updatedAt] = now
            }
        return statement.insertedCount == 1
    }

    override suspend fun lockByCode(code: String): PlaceLabel? =
        PlaceLabelsTable
            .selectAll()
            .where { PlaceLabelsTable.code eq code }
            .forUpdate()
            .firstOrNull()
            ?.toLabel()

    override suspend fun update(
        label: PlaceLabel,
        at: Instant,
    ) {
        val updated =
            PlaceLabelsTable.update({ PlaceLabelsTable.id eq label.id }) {
                it[name] = label.name
                it[description] = label.description
                it[type] = label.type
                it[active] = label.active
                it[updatedAt] = at.toUtcOffset()
            }
        // 잠근 채 방금 읽은 행이라 없을 수 없다. 어긋나면 커밋하지 않고 실패한다.
        check(updated == 1) { "레이블 ${label.id} 를 갱신하지 못함" }
    }

    private fun ResultRow.toLabel() =
        PlaceLabel(
            id = this[PlaceLabelsTable.id],
            code = this[PlaceLabelsTable.code],
            name = this[PlaceLabelsTable.name],
            description = this[PlaceLabelsTable.description],
            type = this[PlaceLabelsTable.type],
            active = this[PlaceLabelsTable.active],
        )
}
