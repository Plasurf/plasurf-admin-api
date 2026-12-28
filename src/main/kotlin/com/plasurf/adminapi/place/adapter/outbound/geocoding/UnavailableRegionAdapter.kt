package com.plasurf.adminapi.place.adapter.outbound.geocoding

import com.plasurf.adminapi.place.application.port.outbound.FindRegionPort
import com.plasurf.adminapi.place.domain.ConfirmedRegion
import com.plasurf.adminapi.place.domain.GeoPosition

/** SGIS 인증 정보를 설정하지 않았을 때 쓴다. 조회에 실패했을 때처럼 행정구역을 비워 둔다. */
class UnavailableRegionAdapter : FindRegionPort {
    override suspend fun regionAt(position: GeoPosition): ConfirmedRegion? = null
}
