package com.plasurf.adminapi.place.adapter.outbound.storage

import com.plasurf.adminapi.place.application.port.outbound.IssuePlacePhotoUploadUrlPort
import com.plasurf.adminapi.place.application.port.outbound.PhotoUploadTarget

/** 서명 키를 설정하지 않았을 때 쓴다. 올릴 수 없는 주소를 주지 않고 실패한다. */
class UnavailablePlacePhotoUploadUrlAdapter : IssuePlacePhotoUploadUrlPort {
    override suspend fun issue(
        storageKey: String,
        contentType: String,
    ): PhotoUploadTarget = error("사진 업로드 주소를 만들 서명 키(ADMIN_STORAGE_HMAC_ACCESS_ID, ADMIN_STORAGE_HMAC_SECRET)가 없다")
}
