package com.plasurf.adminapi.taxonomy.application.service

import com.plasurf.adminapi.shared.auth.AdminPermission
import com.plasurf.adminapi.shared.page.PageSlice
import com.plasurf.adminapi.shared.persistence.TransactionPort
import com.plasurf.adminapi.shared.time.nowInMicros
import com.plasurf.adminapi.taxonomy.application.port.inbound.CreatePlaceCategoryCommand
import com.plasurf.adminapi.taxonomy.application.port.inbound.CreatePlaceCategoryUseCase
import com.plasurf.adminapi.taxonomy.application.port.inbound.ListPlaceCategoriesQuery
import com.plasurf.adminapi.taxonomy.application.port.inbound.ListPlaceCategoriesUseCase
import com.plasurf.adminapi.taxonomy.application.port.inbound.PlaceCategoryPosition
import com.plasurf.adminapi.taxonomy.application.port.inbound.PlaceCategoryResult
import com.plasurf.adminapi.taxonomy.application.port.inbound.UpdatePlaceCategoryCommand
import com.plasurf.adminapi.taxonomy.application.port.inbound.UpdatePlaceCategoryUseCase
import com.plasurf.adminapi.taxonomy.application.port.outbound.PlaceCategoriesPort
import com.plasurf.adminapi.taxonomy.domain.CategoryStillPrimaryException
import com.plasurf.adminapi.taxonomy.domain.PlaceCategory
import com.plasurf.adminapi.taxonomy.domain.TaxonomyCodeDuplicateException
import com.plasurf.adminapi.taxonomy.domain.TaxonomyNotFoundException
import com.plasurf.adminapi.taxonomy.domain.TaxonomyUsage
import org.springframework.stereotype.Service
import java.time.Clock
import java.util.UUID

/**
 * 카테고리 목록·등록·수정. 근거: plasurf-docs design/api/admin.md "카테고리 목록 조회", "카테고리 등록", "카테고리 수정",
 * "분류 사용 장소 수", design/data-model.md `place_categories`, `place_category_assignments`
 *
 * - 셋 다 SUPERADMIN(`OPERATE`)이 필요하다. 권한은 대상 존재 확인보다 먼저 본다. 권한 없는 관리자에게 코드가 있는지가
 *   `403`과 `404`의 차이로 드러나지 않게 한다.
 * - 비활성화는 카테고리 행을 잠근 뒤 대표 연결을 다시 센다. 대표 지정도 같은 행을 잠그고 활성 상태를 확인하므로(data-model
 *   `place_category_assignments`) 비활성화와 대표 지정이 엇갈려 비활성 카테고리가 대표로 남지 않는다.
 * - 감사 대상 작업이 아니다(policies/product-policy.md "감사 기록").
 */
@Service
class PlaceCategoryService(
    private val categories: PlaceCategoriesPort,
    private val transactions: TransactionPort,
    private val clock: Clock,
) : ListPlaceCategoriesUseCase,
    CreatePlaceCategoryUseCase,
    UpdatePlaceCategoryUseCase {
    override suspend fun list(query: ListPlaceCategoriesQuery): PageSlice<PlaceCategoryResult, PlaceCategoryPosition> {
        query.actor.requirePermission(AdminPermission.OPERATE)
        return transactions.inTransaction {
            val page =
                PageSlice.of(categories.findPage(query.after, query.limit.fetchSize), query.limit) {
                    PlaceCategoryPosition(it.sortOrder, it.code)
                }
            val usage = categories.usageOf(page.items.map { it.id })
            page.map { resultOf(it, usage[it.id] ?: TaxonomyUsage.NONE) }
        }
    }

    override suspend fun create(command: CreatePlaceCategoryCommand): PlaceCategoryResult {
        command.actor.requirePermission(AdminPermission.OPERATE)
        val category =
            PlaceCategory(
                id = UUID.randomUUID(),
                code = command.code.value,
                name = command.name,
                description = command.description,
                iconCode = command.icon.code,
                sortOrder = command.sortOrder,
                active = command.active,
            )
        transactions.inTransaction {
            if (!categories.insert(category, clock.nowInMicros())) throw TaxonomyCodeDuplicateException()
        }
        // 방금 만든 카테고리라 연결된 장소가 없다.
        return resultOf(category, TaxonomyUsage.NONE)
    }

    override suspend fun update(command: UpdatePlaceCategoryCommand): PlaceCategoryResult {
        command.actor.requirePermission(AdminPermission.OPERATE)
        return transactions.inTransaction {
            val current = categories.lockByCode(command.code.value) ?: throw TaxonomyNotFoundException()
            // 이미 비활성인 카테고리에 active: false를 다시 보내도 확인한다. 비활성 카테고리에 대표가 남지 않게 하는 규칙이라
            // 요청 시점의 연결로 판정한다 (design/api/admin.md "분류 사용 장소 수": 비활성화 요청은 현재 연결을 다시 확인).
            if (command.active == false) {
                val primaryPlaces = categories.countPrimaryPlaces(current.id)
                if (primaryPlaces > 0) throw CategoryStillPrimaryException(primaryPlaces)
            }
            val updated =
                current.copy(
                    name = command.name ?: current.name,
                    description = if (command.description == null) current.description else command.description.value,
                    iconCode = command.icon?.code ?: current.iconCode,
                    sortOrder = command.sortOrder ?: current.sortOrder,
                    active = command.active ?: current.active,
                )
            if (updated != current) categories.update(updated, clock.nowInMicros())
            resultOf(updated, categories.usageOf(listOf(updated.id))[updated.id] ?: TaxonomyUsage.NONE)
        }
    }

    private fun resultOf(
        category: PlaceCategory,
        usage: TaxonomyUsage,
    ) = PlaceCategoryResult(
        code = category.code,
        name = category.name,
        description = category.description,
        active = category.active,
        sortOrder = category.sortOrder,
        iconCode = category.iconCode,
        placeCount = usage.placeCount,
        primaryPlaceCount = usage.primaryPlaceCount,
    )
}
