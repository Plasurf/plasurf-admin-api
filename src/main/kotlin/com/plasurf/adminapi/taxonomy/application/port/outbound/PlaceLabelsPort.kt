package com.plasurf.adminapi.taxonomy.application.port.outbound

import com.plasurf.adminapi.taxonomy.application.port.inbound.PlaceLabelPosition
import com.plasurf.adminapi.taxonomy.domain.PlaceLabel
import java.time.Instant
import java.util.UUID

/** 레이블 읽기·쓰기와 사용 장소 수. 유스케이스가 연 트랜잭션 안에서 부른다. */
interface PlaceLabelsPort {
    /** `code`(코드 포인트 순) 오름차순으로 [after] 다음부터 최대 [count]건. */
    suspend fun findPage(
        after: PlaceLabelPosition?,
        count: Int,
    ): List<PlaceLabel>

    /** 레이블별 부여된 장소 수. 연결이 없는 레이블은 결과에 없다. */
    suspend fun placeCountsOf(labelIds: Collection<UUID>): Map<UUID, Long>

    /** 코드가 이미 있으면(비활성 포함) 넣지 않고 `false`. 동시 등록도 한쪽만 `true`다. */
    suspend fun insert(
        label: PlaceLabel,
        at: Instant,
    ): Boolean

    /** 코드로 찾아 행을 잠근다. 같은 레이블의 동시 수정을 줄 세운다. */
    suspend fun lockByCode(code: String): PlaceLabel?

    suspend fun update(
        label: PlaceLabel,
        at: Instant,
    )
}
