package com.plasurf.adminapi.moderation.application.port.inbound

import com.plasurf.adminapi.moderation.domain.ModerationAction
import com.plasurf.adminapi.moderation.domain.Report
import com.plasurf.adminapi.moderation.domain.ReportCounts
import com.plasurf.adminapi.moderation.domain.ReportDetail
import com.plasurf.adminapi.moderation.domain.ReportSnapshot
import com.plasurf.adminapi.moderation.domain.ReportTarget
import com.plasurf.adminapi.moderation.domain.ReportTargetSummary
import com.plasurf.adminapi.moderation.domain.ReportTargetType
import com.plasurf.adminapi.moderation.domain.TargetPreview
import com.plasurf.adminapi.shared.auth.AuthenticatedAdmin
import com.plasurf.adminapi.shared.page.PageLimit
import com.plasurf.adminapi.shared.page.PageSlice
import com.plasurf.adminapi.shared.page.TimeIdPosition
import com.plasurf.adminapi.shared.page.TimeKindIdPosition
import java.util.UUID

/** 대상별 신고 목록. 근거: plasurf-docs design/api/admin.md "대상별 신고 목록 조회" */
interface ListReportTargetsUseCase {
    /** 다음 위치의 `kind`는 [ReportTargetType]의 이름이다. */
    suspend fun list(query: ListReportTargetsQuery): PageSlice<ReportTargetResult, TimeKindIdPosition>
}

/** 신고 목록. 근거: plasurf-docs design/api/admin.md "신고 목록 조회" */
interface ListReportsUseCase {
    suspend fun list(query: ListReportsQuery): PageSlice<Report, TimeIdPosition>
}

/** 신고 상세. 근거: plasurf-docs design/api/admin.md "신고 상세 조회" */
interface GetReportUseCase {
    /** @throws com.plasurf.adminapi.moderation.domain.ReportNotFoundException 보관 중인 신고가 없을 때 */
    suspend fun get(query: GetReportQuery): ReportDetail
}

/** 신고 증빙. 근거: plasurf-docs design/api/admin.md "신고 증빙 조회" */
interface GetReportSnapshotUseCase {
    /** @throws com.plasurf.adminapi.moderation.domain.ReportSnapshotNotFoundException 보관 중인 신고가 참조하지 않을 때 */
    suspend fun get(query: GetReportSnapshotQuery): ReportSnapshot
}

/** 신고 증빙 사진 열람. 근거: plasurf-docs design/api/admin.md "신고 증빙 사진 열람" */
interface GetEvidencePhotoUrlUseCase {
    /**
     * 사진을 여는 서명 URL. 발급부터 2분간 유효하다. 주소만 알면 열 수 있으므로 로그에 남기지 않는다.
     *
     * @throws com.plasurf.adminapi.moderation.domain.ReportSnapshotNotFoundException 보관 중인 신고가 참조하지 않는 증빙이거나 그 증빙에 없는 사진일 때
     */
    suspend fun get(query: GetEvidencePhotoUrlQuery): String
}

/** 대상별 신고 수. 근거: plasurf-docs design/api/admin.md "대상별 신고 수 조회" */
interface GetReportCountsUseCase {
    suspend fun get(query: GetReportCountsQuery): ReportCounts
}

/** 노출 제한·해제 이력. 근거: plasurf-docs design/api/admin.md "노출 제한·해제 이력 조회" */
interface ListModerationActionsUseCase {
    suspend fun list(query: ListModerationActionsQuery): PageSlice<ModerationActionResult, TimeIdPosition>
}

/**
 * 관리자 홈의 신고·제한 집계. dashboard가 부른다. "보관 중인 신고"와 "직접 적용 중인 제한"의 판정을 대상별 신고 목록과 한 곳에서
 * 쓰려고 moderation이 센다. 근거: plasurf-docs design/api/admin.md "관리자 홈 운영 요약"
 */
interface GetModerationBacklogUseCase {
    suspend fun get(query: GetModerationBacklogQuery): ModerationBacklogResult
}

/**
 * @property restricted `true`면 직접 적용 중인 제한이 있는 대상, `false`면 없는 대상, `null`이면 모두
 * @property after 이전 페이지 마지막 행의 위치. 첫 페이지는 `null`
 */
data class ListReportTargetsQuery(
    val actor: AuthenticatedAdmin,
    val targetType: ReportTargetType?,
    val restricted: Boolean?,
    val after: TimeKindIdPosition?,
    val limit: PageLimit,
)

/** @property ownerProfileId 신고 당시 대상 소유 프로필. 프로필 자체와 그 프로필이 쓴 게시글·대표 리뷰의 신고를 찾는다 */
data class ListReportsQuery(
    val actor: AuthenticatedAdmin,
    val targetType: ReportTargetType?,
    val targetId: UUID?,
    val ownerProfileId: UUID?,
    val after: TimeIdPosition?,
    val limit: PageLimit,
)

data class GetReportSnapshotQuery(
    val actor: AuthenticatedAdmin,
    val snapshotId: UUID,
)

data class GetEvidencePhotoUrlQuery(
    val actor: AuthenticatedAdmin,
    val snapshotId: UUID,
    val photoId: UUID,
)

data class GetReportQuery(
    val actor: AuthenticatedAdmin,
    val reportId: UUID,
)

data class GetReportCountsQuery(
    val actor: AuthenticatedAdmin,
    val target: ReportTarget,
)

/**
 * 조합 규칙(기본 조회는 `targetType`·`targetId`가 모두 필요하고, `targetId`에는 `targetType`이 필요함)은 inbound web 어댑터가 요청
 * 형식으로 검사하고 여기서도 다시 확인한다.
 */
data class ListModerationActionsQuery(
    val actor: AuthenticatedAdmin,
    val activeOnly: Boolean,
    val targetType: ReportTargetType?,
    val targetId: UUID?,
    val after: TimeIdPosition?,
    val limit: PageLimit,
) {
    init {
        require(targetId == null || targetType != null) { "targetId에는 targetType이 필요하다" }
        require(activeOnly || targetId != null) { "기본 조회에는 targetType과 targetId가 필요하다" }
    }
}

data class GetModerationBacklogQuery(
    val actor: AuthenticatedAdmin,
)

/** @property targetPreview 조회 시점의 대상 정보. 원본이 없거나 구성할 수 없으면 `null` */
data class ReportTargetResult(
    val summary: ReportTargetSummary,
    val targetPreview: TargetPreview?,
)

/** @property targetPreview 활성 제한 목록(`activeOnly`)에서만 읽는다. 일반 이력과 구성할 수 없는 대상은 `null` */
data class ModerationActionResult(
    val action: ModerationAction,
    val targetPreview: TargetPreview?,
)

/**
 * @property unrestrictedReportTargetCount 보관 중인 신고가 있고 직접 적용 중인 제한이 없는 대상 수
 * @property activeRestrictionCount 적용 중인 제한 수. 근거 신고가 없는 제한도 센다
 */
data class ModerationBacklogResult(
    val unrestrictedReportTargetCount: Long,
    val activeRestrictionCount: Long,
)
