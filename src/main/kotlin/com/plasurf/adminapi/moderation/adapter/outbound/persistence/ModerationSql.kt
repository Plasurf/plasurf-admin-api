package com.plasurf.adminapi.moderation.adapter.outbound.persistence

import com.plasurf.adminapi.moderation.domain.ReportTargetType
import io.r2dbc.spi.Row
import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.IColumnType
import org.jetbrains.exposed.v1.core.IntegerColumnType
import org.jetbrains.exposed.v1.core.TextColumnType
import org.jetbrains.exposed.v1.core.java.UUIDColumnType
import org.jetbrains.exposed.v1.core.statements.StatementType
import org.jetbrains.exposed.v1.javatime.JavaOffsetDateTimeColumnType
import org.jetbrains.exposed.v1.r2dbc.transactions.TransactionManager
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/**
 * 신고·조치 조회의 판정식. "보관 중", "적용 중인 제한"을 여기 한 곳에 두고 모든 조회가 함께 쓴다. 대상별 신고 목록의
 * `restricted`와 관리자 홈의 집계가 같은 범위가 되게 하려는 것이다.
 * 근거: plasurf-docs design/data-model.md 5절, design/api/admin.md "신고와 조치의 보관 기한", "관리자 홈 운영 요약"
 */
internal object ModerationSql {
    /** 지금 적용 중인 제한. 대상 종류·ID별로 최대 하나다(plasurf-infra V8 `uq_moderation_active`). */
    fun activeRestriction(alias: String): String = "($alias.action_type = 'RESTRICT_VISIBILITY' AND $alias.ended_at IS NULL)"

    /**
     * 보관 중인 조치: 적용 중인 제한이거나 보관 기한이 [now] 이후. 해제 기록은 원래 제한과 같은 기한을 갖는다.
     * CONTRACT-GAP(#48): 기한이 지났지만 파기 전인 기록은 보관 중으로 보지 않는다.
     */
    fun retainedAction(
        alias: String,
        now: Instant,
    ): SqlPart = SqlPart("(${activeRestriction(alias)} OR $alias.retain_until > ?)", listOf(time(now)))

    /**
     * 보관 중인 신고와 그 실효 보관 기한(`retain_until` 열). 실효 기한은 접수 후 90일(`reports.retain_until`)과 연결된 조치들의
     * 기한 중 가장 늦은 시각이고, 적용 중인 제한의 근거면 `NULL`(무기한)이다. 근거: plasurf-docs design/data-model.md
     * "고유 신고자 수 집계", `moderation_action_reports`
     *
     * CONTRACT-GAP(#48): 실효 기한이 [now] 이후이거나 무기한인 신고만 보관 중으로 본다.
     *
     * 열: `id, snapshot_id, owner_profile_id_at_report, reporter_profile_id, reason_code, description, created_at, target_type,
     * target_id, target_version, retain_until`
     *
     * @param conditions `r`(reports)·`s`(report_snapshots) 별칭으로 쓴 추가 조건
     */
    fun retainedReports(
        now: Instant,
        conditions: List<SqlPart> = emptyList(),
    ): SqlPart {
        val where =
            listOf(SqlPart("(l.pinned IS TRUE OR GREATEST(r.retain_until, l.action_retain_until) > ?)", listOf(time(now)))) +
                conditions
        return SqlPart(
            """
            SELECT r.id, r.snapshot_id, r.owner_profile_id_at_report, r.reporter_profile_id, r.reason_code, r.description,
                   r.created_at, s.target_type, s.target_id, s.target_version,
                   CASE WHEN l.pinned IS TRUE THEN NULL ELSE GREATEST(r.retain_until, l.action_retain_until) END AS retain_until
            FROM reports r
            JOIN report_snapshots s ON s.id = r.snapshot_id
            LEFT JOIN LATERAL (
                SELECT bool_or(${activeRestriction("ma")}) AS pinned, max(ma.retain_until) AS action_retain_until
                FROM moderation_action_reports mar
                JOIN moderation_actions ma ON ma.id = mar.action_id
                WHERE mar.report_id = r.id
            ) l ON TRUE
            WHERE ${where.joinToString(" AND ") { it.sql }}
            """.trimIndent(),
            where.flatMap { it.args },
        )
    }

    /**
     * 보관 중인 신고를 대상 종류·ID로 묶은 행과 대상에 직접 적용 중인 제한. 프로필의 제한은 그 프로필의 게시글·리뷰에 걸린 제한으로
     * 세지 않는다(같은 종류·ID만 연결). 근거: plasurf-docs design/api/admin.md "대상별 신고 목록 조회"
     *
     * 열: `target_type, target_id, report_count, unique_reporter_account_count, latest_reported_at, next_purge_at,
     * active_restriction_id`
     *
     * @param reportConditions 묶기 전 신고에 거는 조건(`r`·`s` 별칭)
     * @param restricted `true`면 제한 있는 대상, `false`면 없는 대상, `null`이면 모두
     * @param groupConditions 묶은 뒤에 거는 조건(`g` 별칭)
     */
    fun reportTargets(
        now: Instant,
        reportConditions: List<SqlPart>,
        restricted: Boolean?,
        groupConditions: List<SqlPart> = emptyList(),
    ): SqlPart {
        val reports = retainedReports(now, reportConditions)
        val where =
            listOfNotNull(
                restricted?.let { SqlPart(if (it) "a.id IS NOT NULL" else "a.id IS NULL") },
            ) + groupConditions
        return SqlPart(
            """
            SELECT g.target_type, g.target_id, g.report_count, g.unique_reporter_account_count, g.latest_reported_at,
                   g.next_purge_at, a.id AS active_restriction_id
            FROM (
                SELECT rr.target_type, rr.target_id, count(*) AS report_count,
                       count(DISTINCT p.account_id) AS unique_reporter_account_count,
                       max(rr.created_at) AS latest_reported_at, min(rr.retain_until) AS next_purge_at
                FROM (${reports.sql}) rr
                JOIN profiles p ON p.id = rr.reporter_profile_id
                GROUP BY rr.target_type, rr.target_id
            ) g
            LEFT JOIN moderation_actions a
                ON a.target_type = g.target_type AND a.target_id = g.target_id AND ${activeRestriction("a")}
            ${if (where.isEmpty()) "" else "WHERE " + where.joinToString(" AND ") { it.sql }}
            """.trimIndent(),
            reports.args + where.flatMap { it.args },
        )
    }

    /**
     * 대상별 신고 목록의 `targetType` 정렬 순위. 계약 순서 `post`, `profile`, `review`를 명시한다(admin.md "대상별 신고 목록 조회").
     * enum 선언 순서나 문자열 정렬 규칙에 기대지 않는다. 종류가 늘면 `when`이 컴파일 오류로 알려 준다.
     */
    fun targetTypeRank(type: ReportTargetType): Int =
        when (type) {
            ReportTargetType.POST -> 0
            ReportTargetType.PROFILE -> 1
            ReportTargetType.REPRESENTATIVE_REVIEW -> 2
        }

    /** [targetTypeRank]를 SQL로 옮긴 식. 정렬과 커서 비교가 같은 식을 쓴다. */
    fun targetTypeRankSql(column: String): String =
        ReportTargetType.entries.joinToString(" ", prefix = "(CASE $column ", postfix = " END)") {
            "WHEN '${it.name}' THEN ${targetTypeRank(it)}"
        }

    fun time(at: Instant): Pair<IColumnType<*>, Any?> = JavaOffsetDateTimeColumnType() to at.atOffset(ZoneOffset.UTC)

    fun uuid(id: UUID): Pair<IColumnType<*>, Any?> = UUIDColumnType() to id

    fun text(value: String): Pair<IColumnType<*>, Any?> = TextColumnType() to value

    fun int(value: Int): Pair<IColumnType<*>, Any?> = IntegerColumnType() to value

    /** 현재 트랜잭션에서 읽기 문장을 실행한다. 값은 모두 바인딩하고 문장에 붙이지 않는다. */
    suspend fun <T : Any> query(
        part: SqlPart,
        transform: (Row) -> T,
    ): List<T> =
        TransactionManager
            .current()
            .exec(part.sql, part.args, StatementType.SELECT) { transform(it) }
            ?.toList()
            .orEmpty()
            .filterNotNull()
}

/** 바인딩 값과 함께 다니는 SQL 조각. 값은 `?` 자리에 순서대로 들어간다. */
internal data class SqlPart(
    val sql: String,
    val args: List<Pair<IColumnType<*>, Any?>> = emptyList(),
)
