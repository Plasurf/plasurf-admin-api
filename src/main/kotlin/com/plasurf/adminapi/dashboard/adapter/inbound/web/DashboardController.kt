package com.plasurf.adminapi.dashboard.adapter.inbound.web

import com.plasurf.adminapi.dashboard.application.port.inbound.DashboardSummaryResult
import com.plasurf.adminapi.dashboard.application.port.inbound.GetDashboardSummaryQuery
import com.plasurf.adminapi.dashboard.application.port.inbound.GetDashboardSummaryUseCase
import com.plasurf.adminapi.shared.auth.AuthenticatedAdmin
import org.springframework.http.CacheControl
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

/** 관리자 홈 운영 요약. 근거: plasurf-docs design/api/admin.md "관리자 홈 운영 요약", openapi/admin/dashboard.yaml */
@RestController
class DashboardController(
    private val summary: GetDashboardSummaryUseCase,
) {
    @GetMapping("/dashboard/summary")
    suspend fun summary(
        @AuthenticationPrincipal admin: AuthenticatedAdmin,
    ): ResponseEntity<AdminDashboardSummaryResponse> =
        ResponseEntity
            .ok()
            .cacheControl(CacheControl.noStore().cachePrivate())
            .body(AdminDashboardSummaryResponse.from(summary.get(GetDashboardSummaryQuery(admin))))
}

/** OpenAPI: AdminDashboardSummary */
data class AdminDashboardSummaryResponse(
    val unrestrictedReportTargetCount: Long,
    val activeRestrictionCount: Long,
    val temporarilyClosedPlaceCount: Long,
) {
    companion object {
        fun from(result: DashboardSummaryResult) =
            AdminDashboardSummaryResponse(
                unrestrictedReportTargetCount = result.unrestrictedReportTargetCount,
                activeRestrictionCount = result.activeRestrictionCount,
                temporarilyClosedPlaceCount = result.temporarilyClosedPlaceCount,
            )
    }
}
