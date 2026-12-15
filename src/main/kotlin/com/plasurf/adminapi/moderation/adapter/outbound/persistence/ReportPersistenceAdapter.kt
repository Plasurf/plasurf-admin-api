package com.plasurf.adminapi.moderation.adapter.outbound.persistence

import com.plasurf.adminapi.moderation.adapter.outbound.persistence.ModerationSql.int
import com.plasurf.adminapi.moderation.adapter.outbound.persistence.ModerationSql.query
import com.plasurf.adminapi.moderation.adapter.outbound.persistence.ModerationSql.retainedAction
import com.plasurf.adminapi.moderation.adapter.outbound.persistence.ModerationSql.retainedReports
import com.plasurf.adminapi.moderation.adapter.outbound.persistence.ModerationSql.text
import com.plasurf.adminapi.moderation.adapter.outbound.persistence.ModerationSql.time
import com.plasurf.adminapi.moderation.adapter.outbound.persistence.ModerationSql.uuid
import com.plasurf.adminapi.moderation.application.port.outbound.LoadReportsPort
import com.plasurf.adminapi.moderation.domain.Report
import com.plasurf.adminapi.moderation.domain.ReportCounts
import com.plasurf.adminapi.moderation.domain.ReportDetail
import com.plasurf.adminapi.moderation.domain.ReportReason
import com.plasurf.adminapi.moderation.domain.ReportTarget
import com.plasurf.adminapi.moderation.domain.ReportTargetSummary
import com.plasurf.adminapi.moderation.domain.ReportTargetType
import com.plasurf.adminapi.shared.page.TimeIdPosition
import com.plasurf.adminapi.shared.page.TimeKindIdPosition
import io.r2dbc.spi.Row
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID

/**
 * 신고 읽기. 묶음·집계와 보관 판정이 여러 테이블에 걸쳐 Exposed DSL보다 SQL로 쓰는 편이 읽기 쉬워 [ModerationSql]의 문장을 쓴다.
 * 호출하는 유스케이스가 연 트랜잭션 안에서 돈다.
 */
@Component
class ReportPersistenceAdapter : LoadReportsPort {
    // 정렬: latest_reported_at DESC, targetType 순위 ASC(post, profile, review), target_id DESC (admin.md "대상별 신고 목록 조회").
    // targetType 순위는 ModerationSql.targetTypeRank로 명시한다.
    override suspend fun findTargetPage(
        targetType: ReportTargetType?,
        restricted: Boolean?,
        after: TimeKindIdPosition?,
        count: Int,
        now: Instant,
    ): List<ReportTargetSummary> {
        val targets =
            ModerationSql.reportTargets(
                now,
                listOfNotNull(targetType?.let(::typeIs)),
                restricted,
                listOfNotNull(after?.let(::after)),
            )
        val sql =
            targets.sql +
                "\nORDER BY g.latest_reported_at DESC, ${ModerationSql.targetTypeRankSql("g.target_type")} ASC, g.target_id DESC\nLIMIT ?"
        return query(SqlPart(sql, targets.args + int(count))) { row ->
            ReportTargetSummary(
                counts =
                    ReportCounts(
                        target = targetOf(row),
                        reportCount = row.long("report_count"),
                        uniqueReporterAccountCount = row.long("unique_reporter_account_count"),
                    ),
                latestReportedAt = row.instant("latest_reported_at")!!,
                activeRestrictionId = row.uuidOrNull("active_restriction_id"),
                nextPurgeAt = row.instant("next_purge_at"),
            )
        }
    }

    override suspend fun countUnrestrictedTargets(now: Instant): Long {
        val targets = ModerationSql.reportTargets(now, emptyList(), restricted = false)
        return query(SqlPart("SELECT count(*) AS total FROM (${targets.sql}) t", targets.args)) { it.long("total") }.single()
    }

    override suspend fun findReportPage(
        targetType: ReportTargetType?,
        targetId: UUID?,
        ownerProfileId: UUID?,
        after: TimeIdPosition?,
        count: Int,
        now: Instant,
    ): List<Report> {
        val conditions =
            listOfNotNull(
                targetType?.let(::typeIs),
                targetId?.let { SqlPart("s.target_id = ?", listOf(uuid(it))) },
                ownerProfileId?.let { SqlPart("r.owner_profile_id_at_report = ?", listOf(uuid(it))) },
                after?.let {
                    SqlPart(
                        "(r.created_at < ? OR (r.created_at = ? AND r.id < ?))",
                        listOf(time(it.at), time(it.at), uuid(it.id)),
                    )
                },
            )
        val reports = retainedReports(now, conditions)
        val sql = reports.sql + "\nORDER BY r.created_at DESC, r.id DESC\nLIMIT ?"
        return query(SqlPart(sql, reports.args + int(count)), ::reportOf)
    }

    override suspend fun findReport(
        reportId: UUID,
        now: Instant,
    ): ReportDetail? {
        val reports = retainedReports(now, listOf(SqlPart("r.id = ?", listOf(uuid(reportId)))))
        return query(reports) { row ->
            ReportDetail(
                report = reportOf(row),
                reporterProfileId = row.uuid("reporter_profile_id"),
                targetVersion = row.long("target_version"),
                description = row.get("description", String::class.java),
                actionIds = emptyList(),
            )
        }.singleOrNull()?.let { it.copy(actionIds = actionIdsOf(reportId, now)) }
    }

    override suspend fun countsOf(
        target: ReportTarget,
        now: Instant,
    ): ReportCounts {
        val reports =
            retainedReports(now, listOf(typeIs(target.type), SqlPart("s.target_id = ?", listOf(uuid(target.id)))))
        // 고유 신고자는 신고 프로필의 계정으로 센다. 프로필이 삭제돼도 행과 계정 ID가 남는다(data-model "고유 신고자 수 집계").
        val sql =
            "SELECT count(*) AS report_count, count(DISTINCT p.account_id) AS unique_reporter_account_count " +
                "FROM (${reports.sql}) rr JOIN profiles p ON p.id = rr.reporter_profile_id"
        return query(SqlPart(sql, reports.args)) { row ->
            ReportCounts(target, row.long("report_count"), row.long("unique_reporter_account_count"))
        }.single()
    }

    // 보관 중인 조치만 연결 ID로 돌려준다. 신고의 보관 기한이 조치보다 길면 기한이 지난 조치가 연결로 남아 있을 수 있다.
    private suspend fun actionIdsOf(
        reportId: UUID,
        now: Instant,
    ): List<UUID> {
        val retained = retainedAction("ma", now)
        val sql =
            "SELECT ma.id FROM moderation_action_reports mar JOIN moderation_actions ma ON ma.id = mar.action_id " +
                "WHERE mar.report_id = ? AND ${retained.sql} ORDER BY ma.created_at DESC, ma.id DESC"
        return query(SqlPart(sql, listOf(uuid(reportId)) + retained.args)) { it.uuid("id") }
    }

    private fun typeIs(type: ReportTargetType) = SqlPart("s.target_type = ?", listOf(text(type.name)))

    // 커서의 kind는 컨트롤러의 TimeKindIdCursorKey가 ReportTargetType 이름인지 확인했다. 순위로 바꿔 정렬과 같은 식으로 비교한다.
    private fun after(position: TimeKindIdPosition): SqlPart {
        val rank = ModerationSql.targetTypeRank(ReportTargetType.valueOf(position.kind))
        val rankSql = ModerationSql.targetTypeRankSql("g.target_type")
        return SqlPart(
            "(g.latest_reported_at < ? OR (g.latest_reported_at = ? AND ($rankSql > ? OR ($rankSql = ? AND g.target_id < ?))))",
            listOf(time(position.at), time(position.at), int(rank), int(rank), uuid(position.id)),
        )
    }

    private fun reportOf(row: Row) =
        Report(
            id = row.uuid("id"),
            target = targetOf(row),
            ownerProfileIdAtReport = row.uuid("owner_profile_id_at_report"),
            reason = reasonOf(row.get("reason_code", String::class.java)!!),
            createdAt = row.instant("created_at")!!,
            snapshotId = row.uuid("snapshot_id"),
            retainUntil = row.instant("retain_until"),
        )

    private companion object {
        fun targetOf(row: Row) = ReportTarget(ReportTargetType.valueOf(row.get("target_type", String::class.java)!!), row.uuid("target_id"))

        // CONTRACT-GAP(#47): 저장 값이 정해지지 않아 대문자 스네이크로 읽는다. 계약에 없는 사유를 응답에 넣지 않으려고 모르는 값은
        // 서버 오류로 둔다. 값 자체는 신고 증빙이 아니지만 원문을 메시지에 넣지 않는다.
        fun reasonOf(code: String): ReportReason = ReportReason.entries.firstOrNull { it.name == code } ?: error("알 수 없는 신고 사유 코드")
    }
}

internal fun Row.uuid(name: String): UUID = get(name, UUID::class.java)!!

internal fun Row.uuidOrNull(name: String): UUID? = get(name, UUID::class.java)

internal fun Row.long(name: String): Long = get(name, java.lang.Long::class.java)!!.toLong()

internal fun Row.instant(name: String): Instant? = get(name, OffsetDateTime::class.java)?.toInstant()
