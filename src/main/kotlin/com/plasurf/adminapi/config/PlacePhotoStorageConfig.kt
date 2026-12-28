package com.plasurf.adminapi.config

import com.plasurf.adminapi.place.adapter.outbound.storage.CloudStoragePlacePhotoUploadUrlAdapter
import com.plasurf.adminapi.place.adapter.outbound.storage.CloudStoragePlacePhotoUrlAdapter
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

    private fun signer() =
        cloudStorageSignerOf(
            accessId = StorageSetting("ADMIN_STORAGE_HMAC_ACCESS_ID", accessId),
            secret = StorageSetting("ADMIN_STORAGE_HMAC_SECRET", secret),
            StorageSetting("ADMIN_STORAGE_MEDIA_BUCKET", mediaBucket),
            StorageSetting("ADMIN_STORAGE_UPLOADS_BUCKET", uploadsBucket),
        )
}
