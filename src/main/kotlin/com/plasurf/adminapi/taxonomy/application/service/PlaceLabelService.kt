package com.plasurf.adminapi.taxonomy.application.service

import com.plasurf.adminapi.shared.auth.AdminPermission
import com.plasurf.adminapi.shared.page.PageSlice
import com.plasurf.adminapi.shared.persistence.TransactionPort
import com.plasurf.adminapi.shared.time.nowInMicros
import com.plasurf.adminapi.taxonomy.application.port.inbound.CreatePlaceLabelCommand
import com.plasurf.adminapi.taxonomy.application.port.inbound.CreatePlaceLabelUseCase
import com.plasurf.adminapi.taxonomy.application.port.inbound.ListPlaceLabelsQuery
import com.plasurf.adminapi.taxonomy.application.port.inbound.ListPlaceLabelsUseCase
import com.plasurf.adminapi.taxonomy.application.port.inbound.PlaceLabelPosition
import com.plasurf.adminapi.taxonomy.application.port.inbound.PlaceLabelResult
import com.plasurf.adminapi.taxonomy.application.port.inbound.UpdatePlaceLabelCommand
import com.plasurf.adminapi.taxonomy.application.port.inbound.UpdatePlaceLabelUseCase
import com.plasurf.adminapi.taxonomy.application.port.outbound.PlaceLabelsPort
import com.plasurf.adminapi.taxonomy.domain.PlaceLabel
import com.plasurf.adminapi.taxonomy.domain.TaxonomyCodeDuplicateException
import com.plasurf.adminapi.taxonomy.domain.TaxonomyNotFoundException
import org.springframework.stereotype.Service
import java.time.Clock
import java.util.UUID

/**
 * 레이블 목록·등록·수정. 근거: plasurf-docs design/api/admin.md "레이블 목록 조회", "레이블 등록", "레이블 수정",
 * "분류 사용 장소 수", design/data-model.md `place_labels`, `place_label_assignments`
 *
 * - 셋 다 SUPERADMIN(`OPERATE`)이 필요하고, 권한을 대상 존재 확인보다 먼저 본다.
 * - 비활성화해도 기존 연결은 유지한다. 신규 부여에서 빼는 일은 장소 등록·수정이 맡는다.
 * - 감사 대상 작업이 아니다(policies/product-policy.md "감사 기록").
 */
@Service
class PlaceLabelService(
    private val labels: PlaceLabelsPort,
    private val transactions: TransactionPort,
    private val clock: Clock,
) : ListPlaceLabelsUseCase,
    CreatePlaceLabelUseCase,
    UpdatePlaceLabelUseCase {
    override suspend fun list(query: ListPlaceLabelsQuery): PageSlice<PlaceLabelResult, PlaceLabelPosition> {
        query.actor.requirePermission(AdminPermission.OPERATE)
        return transactions.inTransaction {
            val page = PageSlice.of(labels.findPage(query.after, query.limit.fetchSize), query.limit) { PlaceLabelPosition(it.code) }
            val placeCounts = labels.placeCountsOf(page.items.map { it.id })
            page.map { resultOf(it, placeCounts[it.id] ?: 0) }
        }
    }

    override suspend fun create(command: CreatePlaceLabelCommand): PlaceLabelResult {
        command.actor.requirePermission(AdminPermission.OPERATE)
        val label =
            PlaceLabel(
                id = UUID.randomUUID(),
                code = command.code.value,
                name = command.name,
                description = command.description,
                type = command.type.code,
                active = command.active,
            )
        transactions.inTransaction {
            if (!labels.insert(label, clock.nowInMicros())) throw TaxonomyCodeDuplicateException()
        }
        // 방금 만든 레이블이라 연결된 장소가 없다.
        return resultOf(label, 0)
    }

    override suspend fun update(command: UpdatePlaceLabelCommand): PlaceLabelResult {
        command.actor.requirePermission(AdminPermission.OPERATE)
        return transactions.inTransaction {
            val current = labels.lockByCode(command.code.value) ?: throw TaxonomyNotFoundException()
            val updated =
                current.copy(
                    name = command.name ?: current.name,
                    description = if (command.description == null) current.description else command.description.value,
                    type = command.type?.code ?: current.type,
                    active = command.active ?: current.active,
                )
            if (updated != current) labels.update(updated, clock.nowInMicros())
            resultOf(updated, labels.placeCountsOf(listOf(updated.id))[updated.id] ?: 0)
        }
    }

    private fun resultOf(
        label: PlaceLabel,
        placeCount: Long,
    ) = PlaceLabelResult(
        code = label.code,
        name = label.name,
        description = label.description,
        type = label.type,
        active = label.active,
        placeCount = placeCount,
    )
}
