package com.plasurf.adminapi.place.application.service

import com.plasurf.adminapi.place.application.port.inbound.GetPlaceQuery
import com.plasurf.adminapi.place.application.port.inbound.GetPlaceUseCase
import com.plasurf.adminapi.place.application.port.inbound.PlaceDetailResult
import com.plasurf.adminapi.place.application.port.inbound.PlacePosition
import com.plasurf.adminapi.place.application.port.inbound.PlaceSummaryResult
import com.plasurf.adminapi.place.application.port.inbound.SearchPlacesQuery
import com.plasurf.adminapi.place.application.port.inbound.SearchPlacesUseCase
import com.plasurf.adminapi.place.application.port.outbound.LoadPlacesPort
import com.plasurf.adminapi.place.application.port.outbound.SignPlacePhotoUrlsPort
import com.plasurf.adminapi.place.domain.PlaceNotFoundException
import com.plasurf.adminapi.shared.auth.AdminPermission
import com.plasurf.adminapi.shared.page.PageSlice
import com.plasurf.adminapi.shared.persistence.TransactionPort
import org.springframework.stereotype.Service

/**
 * 관리할 장소 검색과 상세 조회. 근거: plasurf-docs design/api/admin.md "관리할 장소 검색", "관리용 장소 상세 조회"
 *
 * - 둘 다 SUPERADMIN(`OPERATE`)이 필요하고, 권한을 대상 존재 확인보다 먼저 본다.
 * - 사진 URL은 트랜잭션을 끝낸 뒤 서명한다. 서명은 외부 호출일 수 있어 DB 연결을 잡고 기다리지 않는다.
 */
@Service
class PlaceQueryService(
    private val places: LoadPlacesPort,
    private val photoUrls: SignPlacePhotoUrlsPort,
    private val transactions: TransactionPort,
) : SearchPlacesUseCase,
    GetPlaceUseCase {
    override suspend fun search(query: SearchPlacesQuery): PageSlice<PlaceSummaryResult, PlacePosition> {
        query.actor.requirePermission(AdminPermission.OPERATE)
        val (page, photoKeys) =
            transactions.inTransaction {
                val fetched = places.findPage(query.filter, query.after, query.limit.fetchSize)
                val page = PageSlice.of(fetched, query.limit) { PlacePosition(it.name, it.id) }
                page to places.primaryPhotoKeysOf(page.items.map { it.id })
            }
        val urls = urlsOf(photoKeys.values)
        return page.map { place -> PlaceSummaryResult(place, photoKeys[place.id]?.let(urls::getValue)) }
    }

    override suspend fun get(query: GetPlaceQuery): PlaceDetailResult {
        query.actor.requirePermission(AdminPermission.OPERATE)
        val place = transactions.inTransaction { places.detailOf(query.placeId) } ?: throw PlaceNotFoundException()
        val urls = urlsOf(place.photos.map { it.storageKey })
        return PlaceDetailResult(place, place.photos.associate { it.id to urls.getValue(it.storageKey) })
    }

    private suspend fun urlsOf(storageKeys: Collection<String>): Map<String, String> =
        if (storageKeys.isEmpty()) emptyMap() else photoUrls.urlsOf(storageKeys)
}
