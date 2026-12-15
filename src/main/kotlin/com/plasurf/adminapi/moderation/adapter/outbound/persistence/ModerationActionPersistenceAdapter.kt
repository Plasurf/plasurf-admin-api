package com.plasurf.adminapi.moderation.adapter.outbound.persistence

import com.plasurf.adminapi.moderation.adapter.outbound.persistence.ModerationSql.activeRestriction
import com.plasurf.adminapi.moderation.adapter.outbound.persistence.ModerationSql.int
import com.plasurf.adminapi.moderation.adapter.outbound.persistence.ModerationSql.query
import com.plasurf.adminapi.moderation.adapter.outbound.persistence.ModerationSql.retainedAction
import com.plasurf.adminapi.moderation.adapter.outbound.persistence.ModerationSql.text
import com.plasurf.adminapi.moderation.adapter.outbound.persistence.ModerationSql.time
import com.plasurf.adminapi.moderation.adapter.outbound.persistence.ModerationSql.uuid
import com.plasurf.adminapi.moderation.application.port.outbound.LoadModerationActionsPort
import com.plasurf.adminapi.moderation.domain.ModerationAction
import com.plasurf.adminapi.moderation.domain.ModerationActionType
import com.plasurf.adminapi.moderation.domain.ReportTarget
import com.plasurf.adminapi.moderation.domain.ReportTargetType
import com.plasurf.adminapi.shared.page.TimeIdPosition
import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.r2dbc.selectAll
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.UUID

/** 노출 제한·해제 기록 읽기. 판정식은 [ModerationSql]과 같다. 한 페이지를 읽은 뒤 근거 신고를 조치 ID 묶음으로 한 번 읽는다. */
@Component
class ModerationActionPersistenceAdapter : LoadModerationActionsPort {
    override suspend fun findActionPage(
        activeOnly: Boolean,
        targetType: ReportTargetType?,
        targetId: UUID?,
        after: TimeIdPosition?,
        count: Int,
        now: Instant,
    ): List<ModerationAction> {
        val conditions =
            listOfNotNull(
                retainedAction("ma", now),
                SqlPart(activeRestriction("ma")).takeIf { activeOnly },
                targetType?.let { SqlPart("ma.target_type = ?", listOf(text(it.name))) },
                targetId?.let { SqlPart("ma.target_id = ?", listOf(uuid(it))) },
                after?.let {
                    SqlPart("(ma.created_at < ? OR (ma.created_at = ? AND ma.id < ?))", listOf(time(it.at), time(it.at), uuid(it.id)))
                },
            )
        val sql =
            """
            SELECT ma.id, ma.target_type, ma.target_id, ma.action_type, ma.reason_text, ma.reverses_action_id, ma.created_at,
                   ma.ended_at, ma.retain_until
            FROM moderation_actions ma
            WHERE ${conditions.joinToString(" AND ") { it.sql }}
            ORDER BY ma.created_at DESC, ma.id DESC
            LIMIT ?
            """.trimIndent()
        val actions =
            query(SqlPart(sql, conditions.flatMap { it.args } + int(count))) { row ->
                ModerationAction(
                    id = row.uuid("id"),
                    target = ReportTarget(ReportTargetType.valueOf(row.get("target_type", String::class.java)!!), row.uuid("target_id")),
                    actionType = ModerationActionType.valueOf(row.get("action_type", String::class.java)!!),
                    reason = row.get("reason_text", String::class.java)!!,
                    reportIds = emptyList(),
                    reversesActionId = row.uuidOrNull("reverses_action_id"),
                    createdAt = row.instant("created_at")!!,
                    endedAt = row.instant("ended_at"),
                    retainUntil = row.instant("retain_until"),
                )
            }
        val reports = reportIdsOf(actions.map { it.id })
        return actions.map { it.copy(reportIds = reports[it.id].orEmpty()) }
    }

    override suspend fun countActiveRestrictions(): Long =
        query(SqlPart("SELECT count(*) AS total FROM moderation_actions ma WHERE ${activeRestriction("ma")}")) { it.long("total") }
            .single()

    // 보관 중인 조치의 근거 신고는 조치보다 먼저 파기되지 않는다(신고의 보관 기한이 연결된 조치 기한을 포함). 그래서 거르지 않는다.
    private suspend fun reportIdsOf(actionIds: List<UUID>): Map<UUID, List<UUID>> {
        if (actionIds.isEmpty()) return emptyMap()
        return ModerationActionReportsTable
            .selectAll()
            .where { ModerationActionReportsTable.actionId inList actionIds }
            .orderBy(ModerationActionReportsTable.reportId to SortOrder.ASC)
            .toList()
            .groupBy({ it[ModerationActionReportsTable.actionId] }, { it[ModerationActionReportsTable.reportId] })
    }
}
