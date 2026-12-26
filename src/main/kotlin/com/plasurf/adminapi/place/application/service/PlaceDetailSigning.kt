package com.plasurf.adminapi.place.application.service

import com.plasurf.adminapi.place.application.port.inbound.PlaceDetailResult
import com.plasurf.adminapi.place.application.port.outbound.SignPlacePhotoUrlsPort
import com.plasurf.adminapi.place.domain.PlaceDetail

/** 상세에 사진 URL을 붙인다. 서명은 외부 호출일 수 있어 트랜잭션을 끝낸 뒤 부른다. */
internal suspend fun SignPlacePhotoUrlsPort.sign(place: PlaceDetail): PlaceDetailResult {
    if (place.photos.isEmpty()) return PlaceDetailResult(place, emptyMap())
    val urls = urlsOf(place.photos.map { it.storageKey })
    return PlaceDetailResult(place, place.photos.associate { it.id to urls.getValue(it.storageKey) })
}
