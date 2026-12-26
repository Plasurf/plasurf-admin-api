package com.plasurf.adminapi.place.adapter.outbound.storage

import com.plasurf.adminapi.place.application.port.outbound.SignPlacePhotoUrlsPort
import org.springframework.stereotype.Component

/**
 * 서명 URL 발급을 붙이기 전의 자리. 장소에 사진을 연결하는 기능과 저장소 설정이 아직 없어 사진이 있는 장소가 생기지 않는다.
 * 그 전에 사진이 생기면 사진이 없는 것처럼 답하지 않고 실패한다. 사진 업로드를 구현할 때 실제 서명 어댑터로 바꾼다.
 */
@Component
class UnavailablePlacePhotoUrlAdapter : SignPlacePhotoUrlsPort {
    // CONTRACT-GAP(#99): 계약은 5분짜리 서명 URL을 요구하지만 저장소 설정과 서명 권한이 없어, 사진이 있으면 실패한다.
    override suspend fun urlsOf(storageKeys: Collection<String>): Map<String, String> =
        error("장소 사진 서명 URL 발급을 아직 지원하지 않는데 사진이 연결된 장소가 있다: ${storageKeys.size}장")
}
