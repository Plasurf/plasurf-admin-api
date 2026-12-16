package com.plasurf.adminapi.moderation.adapter.outbound.persistence

import com.plasurf.adminapi.moderation.adapter.outbound.persistence.ModerationSql.activeRestriction
import com.plasurf.adminapi.moderation.adapter.outbound.persistence.ModerationSql.query
import com.plasurf.adminapi.moderation.adapter.outbound.persistence.ModerationSql.text
import com.plasurf.adminapi.moderation.adapter.outbound.persistence.ModerationSql.uuid
import com.plasurf.adminapi.moderation.application.port.outbound.NewModerationAction
import com.plasurf.adminapi.moderation.application.port.outbound.RecordModerationActionPort
import com.plasurf.adminapi.moderation.application.port.outbound.StoredModerationAction
import com.plasurf.adminapi.moderation.domain.LinkableReport
import com.plasurf.adminapi.moderation.domain.ModerationActionType
import com.plasurf.adminapi.moderation.domain.ReportTarget
import com.plasurf.adminapi.moderation.domain.ReportTargetType
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.r2dbc.batchInsert
import org.jetbrains.exposed.v1.r2dbc.insert
import org.jetbrains.exposed.v1.r2dbc.update
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/**
 * 노출 제한·해제 쓰기. 호출하는 유스케이스가 연 트랜잭션 안에서 돈다.
 * 근거: plasurf-docs design/data-model.md `moderation_actions`, `moderation_action_reports`, `profiles`, `posts`, `profile_places`,
 * plasurf-infra V8 `uq_moderation_active`, `moderation_actions` UNIQUE(`reverses_action_id`)
 */
@Component
class ModerationActionWriteAdapter : RecordModerationActionPort {
    // 트랜잭션 단위 advisory lock. 키는 대상 종류·ID에서 만든 64비트 해시다. 다른 대상과 해시가 겹치면 잠시 더 기다릴 뿐이다.
    override suspend fun lockTarget(target: ReportTarget) {
        query(
            SqlPart(
                "SELECT 1 AS locked FROM (SELECT pg_advisory_xact_lock(hashtextextended(?, 0))) l",
                listOf(text("moderation-target:${target.type.name}:${target.id}")),
            ),
        ) { it.get("locked", Integer::class.java)!! }
    }

    // 삭제 표시: 프로필은 status = DELETED, 게시글은 영구 삭제로 행이 없고, 대표 리뷰는 삭제하면 review_id가 비워진다.
    override suspend fun subjectProfileOf(target: ReportTarget): UUID? {
        val sql =
            when (target.type) {
                ReportTargetType.PROFILE -> "SELECT id AS subject FROM profiles WHERE id = ? AND status = 'ACTIVE'"
                ReportTargetType.POST -> "SELECT author_profile_id AS subject FROM posts WHERE id = ?"
                ReportTargetType.REPRESENTATIVE_REVIEW -> "SELECT profile_id AS subject FROM profile_places WHERE review_id = ?"
            }
        return query(SqlPart(sql, listOf(uuid(target.id)))) { it.uuid("subject") }.singleOrNull()
    }

    override suspend fun activeRestrictionOf(target: ReportTarget): UUID? =
        query(
            SqlPart(
                "SELECT ma.id FROM moderation_actions ma WHERE ma.target_type = ? AND ma.target_id = ? AND ${activeRestriction("ma")}",
                listOf(text(target.type.name), uuid(target.id)),
            ),
        ) { it.uuid("id") }.singleOrNull()

    override suspend fun findActionForUpdate(actionId: UUID): StoredModerationAction? =
        query(
            SqlPart(
                "SELECT id, target_type, target_id, action_type, subject_profile_id, ended_at FROM moderation_actions WHERE id = ? FOR UPDATE",
                listOf(uuid(actionId)),
            ),
        ) {
            StoredModerationAction(
                id = it.uuid("id"),
                target = ReportTarget(ReportTargetType.valueOf(it.get("target_type", String::class.java)!!), it.uuid("target_id")),
                actionType = ModerationActionType.valueOf(it.get("action_type", String::class.java)!!),
                subjectProfileId = it.uuid("subject_profile_id"),
                endedAt = it.instant("ended_at"),
            )
        }.singleOrNull()

    override suspend fun retainedReports(
        reportIds: Set<UUID>,
        now: Instant,
    ): List<LinkableReport> {
        // 빈 목록이면 `IN ()`이 되어 SQL 문법 오류다. 호출부가 막더라도 포트 구현에서 막는다.
        if (reportIds.isEmpty()) return emptyList()
        val ids = reportIds.toList()
        val placeholders = ids.joinToString(", ") { "?" }
        // 먼저 신고 행을 공유 잠금한다. 보관 판정식에는 집계가 있어 잠금 절을 함께 쓸 수 없어 나눈다.
        query(SqlPart("SELECT id FROM reports WHERE id IN ($placeholders) FOR SHARE", ids.map(::uuid))) { it.uuid("id") }
        val retained = ModerationSql.retainedReports(now, listOf(SqlPart("r.id IN ($placeholders)", ids.map(::uuid))))
        return query(retained) {
            LinkableReport(
                id = it.uuid("id"),
                target = ReportTarget(ReportTargetType.valueOf(it.get("target_type", String::class.java)!!), it.uuid("target_id")),
                ownerProfileIdAtReport = it.uuid("owner_profile_id_at_report"),
            )
        }
    }

    override suspend fun insertAction(action: NewModerationAction) {
        ModerationActionsTable.insert {
            it[id] = action.id
            it[targetType] = action.target.type.name
            it[targetId] = action.target.id
            it[subjectProfileId] = action.subjectProfileId
            it[actionType] = action.actionType.name
            it[reasonText] = action.reason
            it[actorAdminId] = action.actorAdminId
            it[reversesActionId] = action.reversesActionId
            it[createdAt] = action.createdAt.atOffset(ZoneOffset.UTC)
            it[retainUntil] = action.retainUntil?.atOffset(ZoneOffset.UTC)
        }
    }

    override suspend fun endRestriction(
        actionId: UUID,
        endedAt: Instant,
        retainUntil: Instant,
    ) {
        val updated =
            ModerationActionsTable.update({ (ModerationActionsTable.id eq actionId) and ModerationActionsTable.endedAt.isNull() }) {
                it[ModerationActionsTable.endedAt] = endedAt.atOffset(ZoneOffset.UTC)
                it[ModerationActionsTable.retainUntil] = retainUntil.atOffset(ZoneOffset.UTC)
            }
        // 대상 잠금과 행 잠금 아래에서 적용 중임을 확인한 제한이다. 어긋나면 커밋하지 않고 실패한다.
        check(updated == 1) { "제한 $actionId 를 끝내지 못함" }
    }

    override suspend fun linkReports(
        actionId: UUID,
        reportIds: Collection<UUID>,
    ) {
        if (reportIds.isEmpty()) return
        ModerationActionReportsTable.batchInsert(reportIds) { reportId ->
            this[ModerationActionReportsTable.actionId] = actionId
            this[ModerationActionReportsTable.reportId] = reportId
        }
    }
}
