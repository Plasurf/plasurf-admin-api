package com.plasurf.adminapi.place.application.port.outbound

import java.time.Instant

/**
 * 브라우저가 원본 사진을 저장소에 직접 올릴 서명 URL 발급. 유효시간은 발급부터 10분이다. 서버에서 계산하고 외부 호출이 없어 트랜잭션
 * 안에서 불러도 된다.
 * 근거: plasurf-docs design/data-lifecycle.md "업로드와 변환", design/api/README.md "이미지 업로드 공통 규약"
 */
interface IssuePlacePhotoUploadUrlPort {
    /** [storageKey]에 [contentType] 파일을 올릴 주소. 발급하지 못하면 예외를 던진다. */
    suspend fun issue(
        storageKey: String,
        contentType: String,
    ): PhotoUploadTarget
}

/** @property headers 브라우저가 `PUT`에 그대로 보내야 하는 헤더. 서명에 들어 있어 빠지거나 다르면 저장소가 거절한다 */
data class PhotoUploadTarget(
    val url: String,
    val headers: Map<String, String>,
    val expiresAt: Instant,
)
