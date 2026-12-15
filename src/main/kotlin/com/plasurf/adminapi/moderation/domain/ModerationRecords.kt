package com.plasurf.adminapi.moderation.domain

import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

/**
 * 신고·조치 대상 종류. 이름이 DB 값(`report_snapshots.target_type`, `moderation_actions.target_type`)이다.
 * 근거: plasurf-docs design/data-model.md `report_snapshots`
 *
 * 대상별 신고 목록의 정렬 순서는 선언 순서가 아니라 persistence 어댑터의 명시 순위(`ModerationSql.targetTypeRank`)로 정한다.
 */
enum class ReportTargetType {
    POST,
    PROFILE,
    REPRESENTATIVE_REVIEW,
}

/** 신고·조치 대상. 대상이 삭제돼도 신고와 조치는 이 논리 식별자로 남는다. */
data class ReportTarget(
    val type: ReportTargetType,
    val id: UUID,
)

/**
 * 신고 사유. 근거: plasurf-docs design/api/openapi/admin/moderation.yaml `AdminReportSummary.reason`
 *
 * CONTRACT-GAP(#47): `reports.reason_code` 저장 값이 정해져 있지 않아 API 값의 대문자 스네이크로 둔다.
 */
enum class ReportReason {
    SPAM,
    HARASSMENT,
    HATE,
    SEXUAL_CONTENT,
    IMPERSONATION,
    OTHER,
}

enum class ModerationActionType {
    RESTRICT_VISIBILITY,
    RELEASE_VISIBILITY,
}

/**
 * 보관 중인 신고 한 건. 근거: plasurf-docs design/api/admin.md "신고와 증빙 응답 형식", "신고와 조치의 보관 기한"
 *
 * @property retainUntil 실효 보관 기한: 접수 후 90일과 연결된 조치 기한 중 가장 늦은 시각. 적용 중인 제한의 근거면 `null`
 */
data class Report(
    val id: UUID,
    val target: ReportTarget,
    val ownerProfileIdAtReport: UUID,
    val reason: ReportReason,
    val createdAt: Instant,
    val snapshotId: UUID,
    val retainUntil: Instant?,
)

/**
 * 신고 상세. 설명은 신고자가 쓴 원문이라 로그·오류에 남기지 않는다(`toString`에서 뺀다).
 *
 * @property targetVersion 신고 당시 대상의 콘텐츠 버전
 * @property actionIds 이 신고를 근거로 연결한 보관 중인 조치. 최신 조치부터
 */
data class ReportDetail(
    val report: Report,
    val reporterProfileId: UUID,
    val targetVersion: Long,
    val description: String?,
    val actionIds: List<UUID>,
) {
    override fun toString(): String =
        "ReportDetail(report=$report, reporterProfileId=$reporterProfileId, targetVersion=$targetVersion, description=<hidden>, " +
            "actionIds=$actionIds)"
}

/**
 * 대상의 보관 중인 신고 수. 근거: plasurf-docs design/api/admin.md "대상별 신고 수 조회"
 *
 * @property uniqueReporterAccountCount 버전 전체에서 신고한 계정 수. 한 계정의 여러 프로필은 하나로 센다
 */
data class ReportCounts(
    val target: ReportTarget,
    val reportCount: Long,
    val uniqueReporterAccountCount: Long,
)

/**
 * 대상별 신고 목록의 한 행. 근거: plasurf-docs design/api/admin.md "대상별 신고 목록 조회"
 *
 * @property activeRestrictionId 대상에 직접 적용 중인 제한. 없으면 `null`
 * @property nextPurgeAt 보관 중인 신고 중 날짜가 정해진 실효 보관 기한의 최솟값. 없으면 `null`
 */
data class ReportTargetSummary(
    val counts: ReportCounts,
    val latestReportedAt: Instant,
    val activeRestrictionId: UUID?,
    val nextPurgeAt: Instant?,
)

/**
 * 노출 제한·해제 기록. 근거: plasurf-docs design/api/admin.md "조치 응답 형식". 판단 근거(`reason`)는 관리자가 쓴 원문이라
 * `toString`에서 뺀다.
 *
 * @property reportIds 근거로 연결한 신고
 * @property endedAt 제한이 끝난 시각. 활성 제한과 해제 기록은 `null`
 * @property retainUntil 제한 종료 후 90일. 활성 제한은 `null`, 해제 기록은 원래 제한과 같다
 */
data class ModerationAction(
    val id: UUID,
    val target: ReportTarget,
    val actionType: ModerationActionType,
    val reason: String,
    val reportIds: List<UUID>,
    val reversesActionId: UUID?,
    val createdAt: Instant,
    val endedAt: Instant?,
    val retainUntil: Instant?,
) {
    /** 지금 적용 중인 제한. 근거: plasurf-docs design/data-model.md `moderation_actions` "현재 노출 제한" */
    val active: Boolean get() = actionType == ModerationActionType.RESTRICT_VISIBILITY && endedAt == null

    override fun toString(): String =
        "ModerationAction(id=$id, target=$target, actionType=$actionType, reason=<hidden>, reportIds=$reportIds, " +
            "reversesActionId=$reversesActionId, createdAt=$createdAt, endedAt=$endedAt, retainUntil=$retainUntil)"
}

/**
 * 조회 시점의 대상 정보. 근거: plasurf-docs design/api/admin.md "신고 대상 미리보기"
 * 원본이 삭제됐거나 구성할 수 없으면 미리보기 자체가 없다(`null`).
 */
sealed interface TargetPreview {
    data class Profile(
        val username: String,
        val nickname: String?,
    ) : TargetPreview

    data class Post(
        val place: PlaceRef,
    ) : TargetPreview

    /** @property rating 0.5 단위 1~5. 별점이 없으면 `null` */
    data class Review(
        val place: PlaceRef,
        val rating: BigDecimal?,
    ) : TargetPreview
}

data class PlaceRef(
    val id: UUID,
    val name: String,
)
