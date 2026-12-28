package com.plasurf.adminapi.place.application.port.outbound

/**
 * 공용 장소 사진의 열람용 서명 URL 발급. 유효시간은 발급부터 5분이다. 서버에서 계산하고 외부 호출이 없어 트랜잭션 안에서 불러도 된다.
 * 근거: plasurf-docs design/data-lifecycle.md "공용 장소 사진", infrastructure/deployment.md "회원·관리자 API의 URL 서명"
 */
interface SignPlacePhotoUrlsPort {
    /** 객체 키별 URL. [storageKeys]의 모든 키가 결과에 있다. 하나라도 발급하지 못하면 예외를 던진다. */
    suspend fun urlsOf(storageKeys: Collection<String>): Map<String, String>
}
