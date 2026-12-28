package com.plasurf.adminapi.place.application.service

import com.plasurf.adminapi.place.application.port.inbound.PlaceDetailResult
import com.plasurf.adminapi.place.application.port.outbound.FindRegionPort
import com.plasurf.adminapi.place.application.port.outbound.SavePlacesPort
import com.plasurf.adminapi.shared.persistence.TransactionPort
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import kotlin.coroutines.cancellation.CancellationException

/**
 * 새로 저장한 좌표의 행정구역 확인. 근거: plasurf-docs design/external-integrations.md "관리자 등록·좌표 변경",
 * design/data-model.md `places`
 *
 * 장소를 커밋한 뒤에 부른다. 외부 호출을 기다리는 동안 장소 행을 잠그지 않고, 조회가 실패해도 저장은 남는다.
 * 조회는 한 번만 한다. 재시도는 SGIS 배치(plasurf-infra)가 `sigungu_code`가 비어 있는 장소를 골라서 한다.
 *
 * CONTRACT-GAP(#127): 조회 결과를 SGIS 배치와 공유할 테이블이 아직 없어 기록하지 않는다. 정상 응답에 시·군·구 코드가 없던 좌표도
 * 배치가 한 번 더 조회한다.
 */
@Component
class PlaceRegionConfirmation(
    private val regions: FindRegionPort,
    private val savePlaces: SavePlacesPort,
    private val transactions: TransactionPort,
) {
    /**
     * 확인한 행정구역을 저장하고 [saved]에 담는다. 확인하지 못했으면 [saved] 그대로다.
     *
     * 그사이 다른 관리자가 좌표를 바꿨으면 저장하지 않는다. 장소를 다시 읽지 않고 [saved]로 답하므로, 그 수정의 버전이 이 응답에
     * 섞이지 않는다.
     */
    suspend fun confirm(saved: PlaceDetailResult): PlaceDetailResult {
        val overview = saved.place.overview
        val region = regions.regionAt(overview.position) ?: return saved
        val stored =
            try {
                transactions.inTransaction { savePlaces.saveRegion(overview.id, overview.position, region) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 장소는 이미 저장됐다. 실패로 답하면 관리자가 같은 장소를 다시 등록한다.
                log.warn("장소 {} 의 행정구역을 저장하지 못했다", overview.id, e)
                false
            }
        return if (stored) saved.copy(place = saved.place.copy(overview = overview.copy(region = region.names))) else saved
    }

    private companion object {
        val log = LoggerFactory.getLogger(PlaceRegionConfirmation::class.java)
    }
}
