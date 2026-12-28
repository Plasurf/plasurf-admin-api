package com.plasurf.adminapi.place.adapter.outbound.storage

import com.plasurf.adminapi.place.application.port.outbound.SignPlacePhotoUrlsPort

/** 서명 키를 설정하지 않았을 때 쓴다. 사진이 없는 것처럼 답하면 틀린 정보가 되므로 실패한다. */
class UnavailablePlacePhotoUrlAdapter : SignPlacePhotoUrlsPort {
    override suspend fun urlsOf(storageKeys: Collection<String>): Map<String, String> =
        error("사진이 연결된 장소가 있는데 서명 키(ADMIN_STORAGE_HMAC_ACCESS_ID, ADMIN_STORAGE_HMAC_SECRET)가 없다: ${storageKeys.size}장")
}
