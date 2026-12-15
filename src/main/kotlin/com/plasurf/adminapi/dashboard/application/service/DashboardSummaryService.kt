package com.plasurf.adminapi.dashboard.application.service

import com.plasurf.adminapi.dashboard.application.port.inbound.DashboardSummaryResult
import com.plasurf.adminapi.dashboard.application.port.inbound.GetDashboardSummaryQuery
import com.plasurf.adminapi.dashboard.application.port.inbound.GetDashboardSummaryUseCase
import com.plasurf.adminapi.dashboard.application.port.outbound.CountPlacesPort
import com.plasurf.adminapi.moderation.application.port.inbound.GetModerationBacklogQuery
import com.plasurf.adminapi.moderation.application.port.inbound.GetModerationBacklogUseCase
import com.plasurf.adminapi.shared.auth.AdminPermission
import com.plasurf.adminapi.shared.persistence.TransactionPort
import org.springframework.stereotype.Service

/**
 * 관리자 홈 운영 요약. 근거: plasurf-docs design/api/admin.md "관리자 홈 운영 요약"
 *
 * 신고·제한 수는 moderation이 센다. "보관 중인 신고"와 "직접 적용 중인 제한"을 대상별 신고 목록과 같은 판정으로 세야
 * `unrestrictedReportTargetCount`가 `GET /report-targets?restricted=false`와 범위가 같다. 세 수는 한 트랜잭션에서 읽는다.
 */
@Service
class DashboardSummaryService(
    private val moderationBacklog: GetModerationBacklogUseCase,
    private val places: CountPlacesPort,
    private val transactions: TransactionPort,
) : GetDashboardSummaryUseCase {
    override suspend fun get(query: GetDashboardSummaryQuery): DashboardSummaryResult {
        query.actor.requirePermission(AdminPermission.OPERATE)
        return transactions.inTransaction {
            val backlog = moderationBacklog.get(GetModerationBacklogQuery(query.actor))
            DashboardSummaryResult(
                unrestrictedReportTargetCount = backlog.unrestrictedReportTargetCount,
                activeRestrictionCount = backlog.activeRestrictionCount,
                temporarilyClosedPlaceCount = places.countTemporarilyClosed(),
            )
        }
    }
}
