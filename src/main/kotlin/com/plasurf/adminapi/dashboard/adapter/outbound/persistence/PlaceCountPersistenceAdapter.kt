package com.plasurf.adminapi.dashboard.adapter.outbound.persistence

import com.plasurf.adminapi.dashboard.application.port.outbound.CountPlacesPort
import kotlinx.coroutines.flow.single
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.count
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.r2dbc.select
import org.springframework.stereotype.Component

/** 장소 집계. 호출하는 유스케이스가 연 트랜잭션 안에서 돈다. */
@Component
class PlaceCountPersistenceAdapter : CountPlacesPort {
    override suspend fun countTemporarilyClosed(): Long {
        val total = DashboardPlacesTable.id.count()
        return DashboardPlacesTable
            .select(total)
            .where { DashboardPlacesTable.businessStatus eq TEMPORARILY_CLOSED }
            .single()[total]
    }

    private companion object {
        const val TEMPORARILY_CLOSED = "TEMPORARILY_CLOSED"
    }
}

// plasurf-infra migrations V2(places), V8(business_status CHECK)과 같은 정의. 쓰는 열만 둔다. 이 저장소는 스키마를 바꾸지 않는다.
internal object DashboardPlacesTable : Table("places") {
    val id = javaUUID("id")
    val businessStatus = text("business_status")

    override val primaryKey = PrimaryKey(id)
}
