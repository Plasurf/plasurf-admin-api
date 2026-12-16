package com.plasurf.adminapi.moderation.adapter.inbound.web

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
import com.plasurf.adminapi.moderation.domain.ReportTarget
import com.plasurf.adminapi.moderation.domain.ReportTargetType
import com.plasurf.adminapi.shared.auth.AuthenticatedAdmin
import com.plasurf.adminapi.shared.error.DomainException
import com.plasurf.adminapi.shared.error.ErrorKind
import com.plasurf.adminapi.shared.page.CursorScope
import com.plasurf.adminapi.shared.page.PageLimit
import com.plasurf.adminapi.shared.page.TimeIdCursorKey
import com.plasurf.adminapi.shared.page.TimeKindIdCursorKey
import com.plasurf.adminapi.shared.page.web.CursorCodec
import com.plasurf.adminapi.shared.page.web.PageResponse
import org.springframework.http.CacheControl
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * 신고·노출 조치 조회. 근거: plasurf-docs design/api/admin.md "신고 증빙과 노출 제한", openapi/admin/moderation.yaml
 *
 * - 커서 범위는 경로, `limit`·`cursor`를 뺀 조회 조건(정리한 값), 현재 관리자다(plasurf-docs design/api/README.md "페이지 조회").
 * - 열거값·불리언 쿼리는 문자열로 받아 계약의 값만 받는다. Spring의 불리언 변환은 `on`·`1` 같은 값도 받아 형식 오류를 숨긴다.
 * - 권한 검사는 유스케이스가 한다. 응답은 열람 권한에 따라 달라지므로 `Cache-Control: private, no-store`다.
 */
@RestController
class ModerationQueryController(
    private val listTargets: ListReportTargetsUseCase,
    private val listReports: ListReportsUseCase,
    private val getReport: GetReportUseCase,
    private val getSnapshot: GetReportSnapshotUseCase,
    private val getCounts: GetReportCountsUseCase,
    private val listActions: ListModerationActionsUseCase,
    private val cursors: CursorCodec,
) {
    @GetMapping("/report-targets")
    suspend fun reportTargets(
        @AuthenticationPrincipal admin: AuthenticatedAdmin,
        @RequestParam(required = false) targetType: String?,
        @RequestParam(required = false) restricted: String?,
        @RequestParam(required = false) cursor: String?,
        @RequestParam(required = false) limit: String?,
    ): ResponseEntity<PageResponse<AdminReportTargetSummaryResponse>> {
        val type = targetType?.let(::targetTypeOf)
        val restrictedFilter = restricted?.let(::booleanOf)
        val pageLimit = PageLimit.parse(limit)
        val scope =
            CursorScope(
                REPORT_TARGETS_ROUTE,
                conditionsOf("targetType" to targetType, "restricted" to restrictedFilter?.toString()),
                admin.adminId.toString(),
            )
        val after = cursors.decode(cursor, scope, TARGET_KEY)
        val page = listTargets.list(ListReportTargetsQuery(admin, type, restrictedFilter, after, pageLimit))
        return ok(
            PageResponse(page.items.map(AdminReportTargetSummaryResponse::from), page.next?.let { cursors.encode(scope, TARGET_KEY, it) }),
        )
    }

    @GetMapping("/reports")
    suspend fun reports(
        @AuthenticationPrincipal admin: AuthenticatedAdmin,
        @RequestParam(required = false) targetType: String?,
        @RequestParam(required = false) targetId: UUID?,
        @RequestParam(required = false) ownerProfileId: UUID?,
        @RequestParam(required = false) cursor: String?,
        @RequestParam(required = false) limit: String?,
    ): ResponseEntity<PageResponse<AdminReportSummaryResponse>> {
        val type = targetType?.let(::targetTypeOf)
        val pageLimit = PageLimit.parse(limit)
        val scope =
            CursorScope(
                REPORTS_ROUTE,
                conditionsOf(
                    "targetType" to targetType,
                    "targetId" to targetId?.toString(),
                    "ownerProfileId" to ownerProfileId?.toString(),
                ),
                admin.adminId.toString(),
            )
        val page =
            listReports.list(
                ListReportsQuery(admin, type, targetId, ownerProfileId, cursors.decode(cursor, scope, TimeIdCursorKey), pageLimit),
            )
        return ok(
            PageResponse(page.items.map(AdminReportSummaryResponse::from), page.next?.let { cursors.encode(scope, TimeIdCursorKey, it) }),
        )
    }

    @GetMapping("/reports/summary")
    suspend fun reportCounts(
        @AuthenticationPrincipal admin: AuthenticatedAdmin,
        @RequestParam targetType: String,
        @RequestParam targetId: UUID,
    ): ResponseEntity<AdminReportCountsResponse> {
        val target = ReportTarget(targetTypeOf(targetType), targetId)
        return ok(AdminReportCountsResponse.from(getCounts.get(GetReportCountsQuery(admin, target))))
    }

    @GetMapping("/reports/{reportId}")
    suspend fun report(
        @AuthenticationPrincipal admin: AuthenticatedAdmin,
        @PathVariable reportId: UUID,
    ): ResponseEntity<AdminReportDetailResponse> = ok(AdminReportDetailResponse.from(getReport.get(GetReportQuery(admin, reportId))))

    @GetMapping("/report-snapshots/{snapshotId}")
    suspend fun reportSnapshot(
        @AuthenticationPrincipal admin: AuthenticatedAdmin,
        @PathVariable snapshotId: UUID,
    ): ResponseEntity<ReportSnapshotResponse> = ok(ReportSnapshotResponse.from(getSnapshot.get(GetReportSnapshotQuery(admin, snapshotId))))

    /** `activeOnly=true`면 항목마다 `targetPreview`가 있는 [ActiveModerationActionResponse], 아니면 [ModerationActionResponse]다. */
    @GetMapping("/moderation-actions")
    suspend fun moderationActions(
        @AuthenticationPrincipal admin: AuthenticatedAdmin,
        @RequestParam(required = false) activeOnly: String?,
        @RequestParam(required = false) targetType: String?,
        @RequestParam(required = false) targetId: UUID?,
        @RequestParam(required = false) cursor: String?,
        @RequestParam(required = false) limit: String?,
    ): ResponseEntity<PageResponse<Any>> {
        val onlyActive = activeOnly?.let(::booleanOf) ?: false
        val type = targetType?.let(::targetTypeOf)
        // 기본 조회는 targetType과 targetId를 함께 보낸다. targetId에는 targetType이 필요하다(admin.md "노출 제한·해제 이력 조회").
        if (targetId != null && type == null) throw invalid()
        if (!onlyActive && targetId == null) throw invalid()
        // CONTRACT-GAP(#56): activeOnly=true에 targetId를 함께 보내는 조합은 계약에 나열되지 않아 400으로 거절한다.
        if (onlyActive && targetId != null) throw invalid()
        val pageLimit = PageLimit.parse(limit)
        val scope =
            CursorScope(
                MODERATION_ACTIONS_ROUTE,
                conditionsOf("activeOnly" to onlyActive.toString(), "targetType" to targetType, "targetId" to targetId?.toString()),
                admin.adminId.toString(),
            )
        val page =
            listActions.list(
                ListModerationActionsQuery(admin, onlyActive, type, targetId, cursors.decode(cursor, scope, TimeIdCursorKey), pageLimit),
            )
        val items: List<Any> =
            if (onlyActive) {
                page.items.map(ActiveModerationActionResponse::from)
            } else {
                page.items.map { ModerationActionResponse.from(it.action) }
            }
        return ok(PageResponse(items, page.next?.let { cursors.encode(scope, TimeIdCursorKey, it) }))
    }

    private fun targetTypeOf(value: String): ReportTargetType = ModerationApiValues.targetTypeOf(value) ?: throw invalid()

    private fun booleanOf(value: String): Boolean =
        when (value) {
            "true" -> true
            "false" -> false
            else -> throw invalid()
        }

    private fun conditionsOf(vararg conditions: Pair<String, String?>): Map<String, String> =
        conditions.mapNotNull { (name, value) -> value?.let { name to it } }.toMap()

    private fun <T : Any> ok(body: T): ResponseEntity<T> =
        ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate()).body(body)

    private fun invalid() = DomainException(ErrorKind.INVALID, "VALIDATION_FAILED", "입력값을 확인해 주세요.")

    private companion object {
        const val REPORT_TARGETS_ROUTE = "report-targets"
        const val REPORTS_ROUTE = "reports"
        const val MODERATION_ACTIONS_ROUTE = "moderation-actions"
        val TARGET_KEY = TimeKindIdCursorKey(ReportTargetType.entries.map { it.name }.toSet())
    }
}
