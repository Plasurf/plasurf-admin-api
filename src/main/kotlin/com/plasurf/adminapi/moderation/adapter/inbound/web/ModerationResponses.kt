package com.plasurf.adminapi.moderation.adapter.inbound.web

import com.plasurf.adminapi.moderation.application.port.inbound.ModerationActionResult
import com.plasurf.adminapi.moderation.application.port.inbound.ReportTargetResult
import com.plasurf.adminapi.moderation.domain.ModerationAction
import com.plasurf.adminapi.moderation.domain.ModerationActionType
import com.plasurf.adminapi.moderation.domain.PlaceRef
import com.plasurf.adminapi.moderation.domain.Report
import com.plasurf.adminapi.moderation.domain.ReportCounts
import com.plasurf.adminapi.moderation.domain.ReportDetail
import com.plasurf.adminapi.moderation.domain.ReportReason
import com.plasurf.adminapi.moderation.domain.ReportTargetType
import com.plasurf.adminapi.moderation.domain.TargetPreview
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

// 계약의 열거값은 소문자 카멜(post, sexualContent, restrictVisibility)이다. DB 값(대문자 스네이크)을 바꾸는 일은 이 어댑터가 한다
// (docs/conventions.md "API 계층"). 계약의 JSON이 평평해 응답끼리 상속하지 않고 필드를 반복한다.

/** OpenAPI: AdminReportSummary */
data class AdminReportSummaryResponse(
    val id: UUID,
    val targetType: String,
    val targetId: UUID,
    val ownerProfileIdAtReport: UUID,
    val reason: String,
    val createdAt: Instant,
    val snapshotId: UUID,
    val retainUntil: Instant?,
) {
    companion object {
        fun from(report: Report) =
            AdminReportSummaryResponse(
                id = report.id,
                targetType = ModerationApiValues.targetType(report.target.type),
                targetId = report.target.id,
                ownerProfileIdAtReport = report.ownerProfileIdAtReport,
                reason = ModerationApiValues.reason(report.reason),
                createdAt = report.createdAt,
                snapshotId = report.snapshotId,
                retainUntil = report.retainUntil,
            )
    }
}

/**
 * OpenAPI: AdminReportDetail. `description`은 신고자가 쓴 원문이라 `toString`에서 뺀다.
 *
 * @property targetVersion OpenAPI ContentVersion. 숫자가 아니라 문자열로 내보낸다
 */
data class AdminReportDetailResponse(
    val id: UUID,
    val targetType: String,
    val targetId: UUID,
    val ownerProfileIdAtReport: UUID,
    val reason: String,
    val createdAt: Instant,
    val snapshotId: UUID,
    val retainUntil: Instant?,
    val reporterProfileId: UUID,
    val targetVersion: String,
    val description: String?,
    val actionIds: List<UUID>,
) {
    override fun toString(): String = "AdminReportDetailResponse(id=$id, targetType=$targetType, targetId=$targetId, description=<hidden>)"

    companion object {
        fun from(detail: ReportDetail): AdminReportDetailResponse {
            val summary = AdminReportSummaryResponse.from(detail.report)
            return AdminReportDetailResponse(
                id = summary.id,
                targetType = summary.targetType,
                targetId = summary.targetId,
                ownerProfileIdAtReport = summary.ownerProfileIdAtReport,
                reason = summary.reason,
                createdAt = summary.createdAt,
                snapshotId = summary.snapshotId,
                retainUntil = summary.retainUntil,
                reporterProfileId = detail.reporterProfileId,
                targetVersion = detail.targetVersion.toString(),
                description = detail.description,
                actionIds = detail.actionIds,
            )
        }
    }
}

/** OpenAPI: AdminReportCounts */
data class AdminReportCountsResponse(
    val targetType: String,
    val targetId: UUID,
    val reportCount: Long,
    val uniqueReporterAccountCount: Long,
) {
    companion object {
        fun from(counts: ReportCounts) =
            AdminReportCountsResponse(
                targetType = ModerationApiValues.targetType(counts.target.type),
                targetId = counts.target.id,
                reportCount = counts.reportCount,
                uniqueReporterAccountCount = counts.uniqueReporterAccountCount,
            )
    }
}

/** OpenAPI: AdminReportTargetSummary */
data class AdminReportTargetSummaryResponse(
    val targetType: String,
    val targetId: UUID,
    val reportCount: Long,
    val uniqueReporterAccountCount: Long,
    val latestReportedAt: Instant,
    val activeRestrictionId: UUID?,
    val targetPreview: TargetPreviewView?,
    val nextPurgeAt: Instant?,
) {
    companion object {
        fun from(result: ReportTargetResult): AdminReportTargetSummaryResponse {
            val counts = result.summary.counts
            return AdminReportTargetSummaryResponse(
                targetType = ModerationApiValues.targetType(counts.target.type),
                targetId = counts.target.id,
                reportCount = counts.reportCount,
                uniqueReporterAccountCount = counts.uniqueReporterAccountCount,
                latestReportedAt = result.summary.latestReportedAt,
                activeRestrictionId = result.summary.activeRestrictionId,
                targetPreview = result.targetPreview?.let(TargetPreviewView::from),
                nextPurgeAt = result.summary.nextPurgeAt,
            )
        }
    }
}

/**
 * OpenAPI: ModerationAction. 일반 이력 조회의 항목이다. `reason`은 관리자가 쓴 판단 근거 원문이라 `toString`에서 뺀다.
 */
data class ModerationActionResponse(
    val id: UUID,
    val targetType: String,
    val targetId: UUID,
    val actionType: String,
    val reason: String,
    val reportIds: List<UUID>,
    val reversesActionId: UUID?,
    val createdAt: Instant,
    val endedAt: Instant?,
    val active: Boolean,
    val retainUntil: Instant?,
) {
    override fun toString(): String = "ModerationActionResponse(id=$id, targetType=$targetType, targetId=$targetId, reason=<hidden>)"

    companion object {
        fun from(action: ModerationAction) =
            ModerationActionResponse(
                id = action.id,
                targetType = ModerationApiValues.targetType(action.target.type),
                targetId = action.target.id,
                actionType = ModerationApiValues.actionType(action.actionType),
                reason = action.reason,
                reportIds = action.reportIds,
                reversesActionId = action.reversesActionId,
                createdAt = action.createdAt,
                endedAt = action.endedAt,
                active = action.active,
                retainUntil = action.retainUntil,
            )
    }
}

/**
 * OpenAPI: ModerationActionPage.items (`activeOnly=true`). [ModerationActionResponse]에 `targetPreview`를 더한다. 계약이 활성 제한
 * 목록에는 이 필드를 반드시 넣고(값은 `null`일 수 있음) 일반 이력에서는 생략하라고 해서 응답을 나눴다.
 */
data class ActiveModerationActionResponse(
    val id: UUID,
    val targetType: String,
    val targetId: UUID,
    val actionType: String,
    val reason: String,
    val reportIds: List<UUID>,
    val reversesActionId: UUID?,
    val createdAt: Instant,
    val endedAt: Instant?,
    val active: Boolean,
    val retainUntil: Instant?,
    val targetPreview: TargetPreviewView?,
) {
    override fun toString(): String = "ActiveModerationActionResponse(id=$id, targetType=$targetType, targetId=$targetId, reason=<hidden>)"

    companion object {
        fun from(result: ModerationActionResult): ActiveModerationActionResponse {
            val action = ModerationActionResponse.from(result.action)
            return ActiveModerationActionResponse(
                id = action.id,
                targetType = action.targetType,
                targetId = action.targetId,
                actionType = action.actionType,
                reason = action.reason,
                reportIds = action.reportIds,
                reversesActionId = action.reversesActionId,
                createdAt = action.createdAt,
                endedAt = action.endedAt,
                active = action.active,
                retainUntil = action.retainUntil,
                targetPreview = result.targetPreview?.let(TargetPreviewView::from),
            )
        }
    }
}

/** OpenAPI: TargetPreview. 행의 `targetType`에 맞는 모양 하나를 쓴다. 선택 값이 없으면 필드를 빼지 않고 `null`로 둔다. */
sealed interface TargetPreviewView {
    /** OpenAPI: TargetPreview (프로필 미리보기) */
    data class ProfilePreviewView(
        val username: String,
        val nickname: String?,
    ) : TargetPreviewView

    /** OpenAPI: TargetPreview (게시글 미리보기) */
    data class PostPreviewView(
        val place: PlaceRefView,
    ) : TargetPreviewView

    /** OpenAPI: TargetPreview (대표 리뷰 미리보기) */
    data class ReviewPreviewView(
        val place: PlaceRefView,
        val rating: BigDecimal?,
    ) : TargetPreviewView

    companion object {
        fun from(preview: TargetPreview): TargetPreviewView =
            when (preview) {
                is TargetPreview.Profile -> ProfilePreviewView(preview.username, preview.nickname)
                is TargetPreview.Post -> PostPreviewView(PlaceRefView.from(preview.place))
                is TargetPreview.Review -> ReviewPreviewView(PlaceRefView.from(preview.place), preview.rating)
            }
    }
}

/** OpenAPI: TargetPreviewPlace */
data class PlaceRefView(
    val id: UUID,
    val name: String,
) {
    companion object {
        fun from(place: PlaceRef) = PlaceRefView(place.id, place.name)
    }
}

/** API 열거값과 도메인 값의 변환. 근거: plasurf-docs design/api/openapi/admin/moderation.yaml */
internal object ModerationApiValues {
    private val targetTypes =
        mapOf(
            ReportTargetType.PROFILE to "profile",
            ReportTargetType.POST to "post",
            ReportTargetType.REPRESENTATIVE_REVIEW to "review",
        )
    private val reasons =
        mapOf(
            ReportReason.SPAM to "spam",
            ReportReason.HARASSMENT to "harassment",
            ReportReason.HATE to "hate",
            ReportReason.SEXUAL_CONTENT to "sexualContent",
            ReportReason.IMPERSONATION to "impersonation",
            ReportReason.OTHER to "other",
        )
    private val actionTypes =
        mapOf(
            ModerationActionType.RESTRICT_VISIBILITY to "restrictVisibility",
            ModerationActionType.RELEASE_VISIBILITY to "releaseVisibility",
        )

    fun targetType(type: ReportTargetType): String = targetTypes.getValue(type)

    /** @return API 값이 아니면 `null` */
    fun targetTypeOf(value: String): ReportTargetType? = targetTypes.entries.firstOrNull { it.value == value }?.key

    fun reason(reason: ReportReason): String = reasons.getValue(reason)

    fun actionType(type: ModerationActionType): String = actionTypes.getValue(type)

    fun actionTypeOf(value: String): ModerationActionType? = actionTypes.entries.firstOrNull { it.value == value }?.key
}
