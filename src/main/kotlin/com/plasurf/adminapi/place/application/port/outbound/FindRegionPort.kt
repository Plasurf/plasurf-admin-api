package com.plasurf.adminapi.place.application.port.outbound

import com.plasurf.adminapi.place.domain.ConfirmedRegion
import com.plasurf.adminapi.place.domain.GeoPosition

/**
 * 좌표의 행정구역 조회. 외부 호출이라 트랜잭션 밖에서 부른다.
 * 근거: plasurf-docs design/external-integrations.md "장소 행정구역 조회"
 */
interface FindRegionPort {
    /** 확인하지 못하면(결과 없음, 실패, 시간 초과) `null`. 늘 제한 시간 안에 돌아오고, 공급자 오류로 예외를 던지지 않는다. */
    suspend fun regionAt(position: GeoPosition): ConfirmedRegion?
}
