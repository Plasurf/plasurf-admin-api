package com.plasurf.adminapi.dashboard.application.port.inbound

import com.plasurf.adminapi.shared.auth.AuthenticatedAdmin

/** 관리자 홈 운영 요약. 근거: plasurf-docs design/api/admin.md "관리자 홈 운영 요약" */
interface GetDashboardSummaryUseCase {
    suspend fun get(query: GetDashboardSummaryQuery): DashboardSummaryResult
}

data class GetDashboardSummaryQuery(
    val actor: AuthenticatedAdmin,
)

/**
 * @property unrestrictedReportTargetCount 대상별 신고 목록의 `restricted=false`와 같은 범위의 대상 수
 * @property activeRestrictionCount 활성 제한 목록의 조치 수
 * @property temporarilyClosedPlaceCount 영업 상태가 휴업인 장소 수
 */
data class DashboardSummaryResult(
    val unrestrictedReportTargetCount: Long,
    val activeRestrictionCount: Long,
    val temporarilyClosedPlaceCount: Long,
)
