package com.plasurf.adminapi.config

import com.plasurf.adminapi.place.adapter.outbound.storage.CloudStoragePlacePhotoUploadUrlAdapter
import com.plasurf.adminapi.place.adapter.outbound.storage.CloudStoragePlacePhotoUrlAdapter
import com.plasurf.adminapi.place.adapter.outbound.storage.CloudStorageUrlSigner
import com.plasurf.adminapi.place.adapter.outbound.storage.UnavailablePlacePhotoUploadUrlAdapter
import com.plasurf.adminapi.place.adapter.outbound.storage.UnavailablePlacePhotoUrlAdapter
import com.plasurf.adminapi.place.application.port.outbound.IssuePlacePhotoUploadUrlPort
import com.plasurf.adminapi.place.application.port.outbound.SignPlacePhotoUrlsPort
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock

/**
 * 장소 사진의 열람·업로드 URL 서명 고르기. 서명 키가 없으면 앱은 뜨고, 사진이 연결된 장소와 업로드 주소 발급에서만 실패한다.
 *
 * plasurf-infra는 버킷 이름을 서명 키보다 먼저 넣으므로 버킷만 있는 것은 정상이다. 키가 하나만 있거나 버킷이 없으면 설정
 * 실수이므로 시작할 때 막는다. 메시지에 값을 넣지 않는다.
 */
@Configuration(proxyBeanMethods = false)
class PlacePhotoStorageConfig(
    @Value("\${plasurf.storage.media-bucket:}") private val mediaBucket: String,
    @Value("\${plasurf.storage.uploads-bucket:}") private val uploadsBucket: String,
    @Value("\${plasurf.storage.hmac.access-id:}") private val accessId: String,
    @Value("\${plasurf.storage.hmac.secret:}") private val secret: String,
    private val clock: Clock,
) {
    @Bean
    fun signPlacePhotoUrlsPort(): SignPlacePhotoUrlsPort =
        signer()?.let { CloudStoragePlacePhotoUrlAdapter(it, mediaBucket, clock) } ?: UnavailablePlacePhotoUrlAdapter()

    @Bean
    fun issuePlacePhotoUploadUrlPort(): IssuePlacePhotoUploadUrlPort =
        signer()?.let { CloudStoragePlacePhotoUploadUrlAdapter(it, uploadsBucket, clock) } ?: UnavailablePlacePhotoUploadUrlAdapter()

    /** 서명 키가 없으면 `null`. */
    private fun signer(): CloudStorageUrlSigner? {
        if (accessId.isEmpty() && secret.isEmpty()) return null
        require(PRINTABLE.matches(accessId) && PRINTABLE.matches(secret)) {
            "ADMIN_STORAGE_HMAC_ACCESS_ID와 ADMIN_STORAGE_HMAC_SECRET은 함께 넣고, 공백이나 줄바꿈이 없어야 한다"
        }
        require(BUCKET.matches(mediaBucket) && BUCKET.matches(uploadsBucket)) {
            "서명 키를 넣으면 버킷 이름(ADMIN_STORAGE_MEDIA_BUCKET, ADMIN_STORAGE_UPLOADS_BUCKET)도 필요하다"
        }
        return CloudStorageUrlSigner(accessId, secret)
    }

    private companion object {
        val PRINTABLE = Regex("[\\x21-\\x7e]+")
        val BUCKET = Regex("[a-z0-9._-]+")
    }
}
