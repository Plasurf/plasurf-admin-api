package com.plasurf.adminapi.taxonomy.application.port.outbound

import com.plasurf.adminapi.taxonomy.application.port.inbound.PlaceCategoryPosition
import com.plasurf.adminapi.taxonomy.domain.PlaceCategory
import com.plasurf.adminapi.taxonomy.domain.TaxonomyUsage
import java.time.Instant
import java.util.UUID

/** 카테고리 읽기·쓰기와 사용 장소 수. 유스케이스가 연 트랜잭션 안에서 부른다. */
interface PlaceCategoriesPort {
    /** `sortOrder`, `code`(코드 포인트 순) 오름차순으로 [after] 다음부터 최대 [count]건. */
    suspend fun findPage(
        after: PlaceCategoryPosition?,
        count: Int,
    ): List<PlaceCategory>

    /** 카테고리별 사용 장소 수. 연결이 없는 카테고리는 결과에 없다. */
    suspend fun usageOf(categoryIds: Collection<UUID>): Map<UUID, TaxonomyUsage>

    /** 코드가 이미 있으면(비활성 포함) 넣지 않고 `false`. 동시 등록도 한쪽만 `true`다. */
    suspend fun insert(
        category: PlaceCategory,
        at: Instant,
    ): Boolean

    /** 코드로 찾아 행을 잠근다. 대표 지정과 비활성화를 이 잠금으로 줄 세운다(data-model `place_category_assignments`). */
    suspend fun lockByCode(code: String): PlaceCategory?

    /** 이 카테고리를 대표로 쓰는 장소 수. */
    suspend fun countPrimaryPlaces(categoryId: UUID): Long

    suspend fun update(
        category: PlaceCategory,
        at: Instant,
    )
}
