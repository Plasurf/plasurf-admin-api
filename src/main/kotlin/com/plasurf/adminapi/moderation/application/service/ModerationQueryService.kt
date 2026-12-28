package com.plasurf.adminapi.moderation.application.service

import com.plasurf.adminapi.moderation.application.port.inbound.GetEvidencePhotoUrlQuery
import com.plasurf.adminapi.moderation.application.port.inbound.GetEvidencePhotoUrlUseCase
import com.plasurf.adminapi.moderation.application.port.inbound.GetModerationBacklogQuery
import com.plasurf.adminapi.moderation.application.port.inbound.GetModerationBacklogUseCase
import com.plasurf.adminapi.moderation.application.port.inbound.GetReportCountsQuery
import com.plasurf.adminapi.moderation.application.port.inbound.GetReportCountsUseCase
import com.plasurf.adminapi.moderation.application.port.inbound.GetReportQuery
import com.plasurf.adminapi.moderation.application.port.inbound.GetReportSnapshotQuery
import com.plasurf.adminapi.moderation.application.port.inbound.GetReportSnapshotUseCase
import com.plasurf.adminapi.moderation.application.port.inbound.GetReportUseCase
import com.plasurf.adminapi.moderation.application.port.inbound.ListModerationActionsQuery
import com.plasurf.adminapi.moderation.application.port.inbound.ListModerationActionsUseCase
import com.plasurf.adminapi.moderation.application.port.inbound.ListReportTargetsQuery
import com.plasurf.adminapi.moderation.application.port.inbound.ListReportTargetsUseCase
import com.plasurf.adminapi.moderation.application.port.inbound.ListReportsQuery
import com.plasurf.adminapi.moderation.application.port.inbound.ListReportsUseCase
import com.plasurf.adminapi.moderation.application.port.inbound.ModerationActionResult
import com.plasurf.adminapi.moderation.application.port.inbound.ModerationBacklogResult
import com.plasurf.adminapi.moderation.application.port.inbound.ReportTargetResult
import com.plasurf.adminapi.moderation.application.port.outbound.LoadModerationActionsPort
import com.plasurf.adminapi.moderation.application.port.outbound.LoadReportSnapshotsPort
import com.plasurf.adminapi.moderation.application.port.outbound.LoadReportsPort
import com.plasurf.adminapi.moderation.application.port.outbound.LoadTargetPreviewsPort
import com.plasurf.adminapi.moderation.application.port.outbound.SignEvidencePhotoUrlPort
import com.plasurf.adminapi.moderation.domain.Report
import com.plasurf.adminapi.moderation.domain.ReportCounts
import com.plasurf.adminapi.moderation.domain.ReportDetail
import com.plasurf.adminapi.moderation.domain.ReportNotFoundException
import com.plasurf.adminapi.moderation.domain.ReportSnapshot
import com.plasurf.adminapi.moderation.domain.ReportSnapshotNotFoundException
import com.plasurf.adminapi.shared.auth.AdminPermission
import com.plasurf.adminapi.shared.page.PageSlice
import com.plasurf.adminapi.shared.page.TimeIdPosition
import com.plasurf.adminapi.shared.page.TimeKindIdPosition
import com.plasurf.adminapi.shared.persistence.TransactionPort
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.util.UUID

/**
 * 신고·노출 조치 조회. 근거: plasurf-docs design/api/admin.md "신고 증빙과 노출 제한", "관리자 홈 운영 요약"
 *
 * - 모두 SUPERADMIN(`OPERATE`)이 필요하다. 권한은 대상 존재 확인보다 먼저 본다. 그래야 권한 없는 관리자에게 신고가 있는지가
 *   `403`과 `404`의 차이로 드러나지 않는다.
 * - 보관 여부는 요청마다 한 번 읽은 시각으로 판정하고, 한 페이지와 그에 딸린 미리보기를 한 트랜잭션에서 읽는다.
 */
@Service
class ModerationQueryService(
    private val reports: LoadReportsPort,
    private val actions: LoadModerationActionsPort,
    private val previews: LoadTargetPreviewsPort,
    private val snapshots: LoadReportSnapshotsPort,
    private val evidenceUrls: SignEvidencePhotoUrlPort,
    private val transactions: TransactionPort,
    private val clock: Clock,
) : ListReportTargetsUseCase,
    ListReportsUseCase,
    GetReportUseCase,
    GetReportSnapshotUseCase,
    GetEvidencePhotoUrlUseCase,
    GetReportCountsUseCase,
    ListModerationActionsUseCase,
    GetModerationBacklogUseCase {
    override suspend fun list(query: ListReportTargetsQuery): PageSlice<ReportTargetResult, TimeKindIdPosition> {
        query.actor.requirePermission(AdminPermission.OPERATE)
        val now = Instant.now(clock)
        return transactions.inTransaction {
            val fetched = reports.findTargetPage(query.targetType, query.restricted, query.after, query.limit.fetchSize, now)
            val page =
                PageSlice.of(fetched, query.limit) {
                    TimeKindIdPosition(it.latestReportedAt, it.counts.target.type.name, it.counts.target.id)
                }
            val found = previews.previewsOf(page.items.map { it.counts.target })
            page.map { ReportTargetResult(it, found[it.counts.target]) }
        }
    }

    override suspend fun list(query: ListReportsQuery): PageSlice<Report, TimeIdPosition> {
        query.actor.requirePermission(AdminPermission.OPERATE)
        val now = Instant.now(clock)
        return transactions.inTransaction {
            val fetched =
                reports.findReportPage(query.targetType, query.targetId, query.ownerProfileId, query.after, query.limit.fetchSize, now)
            PageSlice.of(fetched, query.limit) { TimeIdPosition(it.createdAt, it.id) }
        }
    }

    override suspend fun get(query: GetReportQuery): ReportDetail {
        query.actor.requirePermission(AdminPermission.OPERATE)
        val now = Instant.now(clock)
        return transactions.inTransaction { reports.findReport(query.reportId, now) } ?: throw ReportNotFoundException()
    }

    override suspend fun get(query: GetReportSnapshotQuery): ReportSnapshot {
        query.actor.requirePermission(AdminPermission.OPERATE)
        return snapshotOf(query.snapshotId)
    }

    override suspend fun get(query: GetEvidencePhotoUrlQuery): String {
        query.actor.requirePermission(AdminPermission.OPERATE)
        val photo = snapshotOf(query.snapshotId).photos.find { it.id == query.photoId } ?: throw ReportSnapshotNotFoundException()
        return evidenceUrls.urlOf(photo)
    }

    private suspend fun snapshotOf(snapshotId: UUID): ReportSnapshot {
        val now = Instant.now(clock)
        return transactions.inTransaction { snapshots.findSnapshot(snapshotId, now) } ?: throw ReportSnapshotNotFoundException()
    }

    override suspend fun get(query: GetReportCountsQuery): ReportCounts {
        query.actor.requirePermission(AdminPermission.OPERATE)
        val now = Instant.now(clock)
        return transactions.inTransaction { reports.countsOf(query.target, now) }
    }

    override suspend fun list(query: ListModerationActionsQuery): PageSlice<ModerationActionResult, TimeIdPosition> {
        query.actor.requirePermission(AdminPermission.OPERATE)
        val now = Instant.now(clock)
        return transactions.inTransaction {
            val fetched =
                actions.findActionPage(query.activeOnly, query.targetType, query.targetId, query.after, query.limit.fetchSize, now)
            val page = PageSlice.of(fetched, query.limit) { TimeIdPosition(it.createdAt, it.id) }
            // 미리보기는 활성 제한 목록에만 넣는다. 일반 이력은 기본 조치 필드만 돌려준다(admin.md "노출 제한·해제 이력 조회").
            val found = if (query.activeOnly) previews.previewsOf(page.items.map { it.target }) else emptyMap()
            page.map { ModerationActionResult(it, found[it.target]) }
        }
    }

    override suspend fun get(query: GetModerationBacklogQuery): ModerationBacklogResult {
        query.actor.requirePermission(AdminPermission.OPERATE)
        val now = Instant.now(clock)
        return transactions.inTransaction {
            ModerationBacklogResult(
                unrestrictedReportTargetCount = reports.countUnrestrictedTargets(now),
                activeRestrictionCount = actions.countActiveRestrictions(),
            )
        }
    }
}
