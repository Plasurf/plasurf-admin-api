package com.plasurf.adminapi.moderation.application.port.outbound

import com.plasurf.adminapi.moderation.domain.ModerationAction
import com.plasurf.adminapi.moderation.domain.Report
import com.plasurf.adminapi.moderation.domain.ReportCounts
import com.plasurf.adminapi.moderation.domain.ReportDetail
import com.plasurf.adminapi.moderation.domain.ReportSnapshot
import com.plasurf.adminapi.moderation.domain.ReportTarget
import com.plasurf.adminapi.moderation.domain.ReportTargetSummary
import com.plasurf.adminapi.moderation.domain.ReportTargetType
import com.plasurf.adminapi.moderation.domain.TargetPreview
import com.plasurf.adminapi.shared.page.TimeIdPosition
import com.plasurf.adminapi.shared.page.TimeKindIdPosition
import java.time.Instant
import java.util.UUID

/**
 * 신고 읽기. "보관 중인 신고"와 실효 보관 기한, "직접 적용 중인 제한"의 판정은 구현 한 곳에서 정하고 모든 조회가 함께 쓴다.
 * 대상별 신고 목록과 관리자 홈의 제한 없는 신고 대상 수가 같은 범위가 되게 하려는 것이다.
 * 근거: plasurf-docs design/data-model.md "고유 신고자 수 집계", design/api/admin.md "신고와 조치의 보관 기한"
 *
 * CONTRACT-GAP(#48): 실효 보관 기한이 [now] 이후이거나 적용 중인 제한의 근거인 신고만 보관 중으로 본다.
 */
interface LoadReportsPort {
    /** `latestReportedAt DESC, targetType ASC, targetId DESC`. 위치의 `kind`는 [ReportTargetType]의 이름이다. */
    suspend fun findTargetPage(
        targetType: ReportTargetType?,
        restricted: Boolean?,
        after: TimeKindIdPosition?,
        count: Int,
        now: Instant,
    ): List<ReportTargetSummary>

    /** [findTargetPage]에서 `restricted=false`로 나오는 대상 전체의 수. */
    suspend fun countUnrestrictedTargets(now: Instant): Long

    /** `createdAt DESC, id DESC`. 필터는 모두 일치해야 한다. */
    suspend fun findReportPage(
        targetType: ReportTargetType?,
        targetId: UUID?,
        ownerProfileId: UUID?,
        after: TimeIdPosition?,
        count: Int,
        now: Instant,
    ): List<Report>

    suspend fun findReport(
        reportId: UUID,
        now: Instant,
    ): ReportDetail?

    suspend fun countsOf(
        target: ReportTarget,
        now: Instant,
    ): ReportCounts
}

/** 신고 증빙 읽기. 근거: plasurf-docs design/data-model.md `report_snapshots` */
interface LoadReportSnapshotsPort {
    /** 보관 중인 신고가 하나라도 참조하는 증빙. 없으면 `null` */
    suspend fun findSnapshot(
        snapshotId: UUID,
        now: Instant,
    ): ReportSnapshot?
}

/** 노출 제한·해제 기록 읽기. 근거: plasurf-docs design/data-model.md `moderation_actions` */
interface LoadModerationActionsPort {
    /**
     * `createdAt DESC, id DESC`. 보관 중인 기록만 읽는다(활성 제한, 또는 보관 기한이 [now] 이후).
     * CONTRACT-GAP(#48): 보관 기한이 지났지만 파기 전인 기록은 뺀다.
     *
     * @param activeOnly `true`면 종료되지 않은 제한만
     */
    suspend fun findActionPage(
        activeOnly: Boolean,
        targetType: ReportTargetType?,
        targetId: UUID?,
        after: TimeIdPosition?,
        count: Int,
        now: Instant,
    ): List<ModerationAction>

    /** 적용 중인 제한 수. [findActionPage]의 `activeOnly=true` 범위와 같다. */
    suspend fun countActiveRestrictions(): Long
}

/** 회원 콘텐츠의 현재 상태로 만드는 대상 미리보기. 읽기만 한다. 근거: plasurf-docs design/api/admin.md "신고 대상 미리보기" */
interface LoadTargetPreviewsPort {
    /** 구성할 수 있는 대상만 결과에 있다. 원본이 삭제됐거나 장소를 찾을 수 없으면 빠진다. */
    suspend fun previewsOf(targets: Collection<ReportTarget>): Map<ReportTarget, TargetPreview>
}
