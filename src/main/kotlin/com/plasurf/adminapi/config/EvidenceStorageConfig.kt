package com.plasurf.adminapi.config

import com.plasurf.adminapi.moderation.adapter.outbound.storage.CloudStorageEvidencePhotoUrlAdapter
import com.plasurf.adminapi.moderation.adapter.outbound.storage.UnavailableEvidencePhotoUrlAdapter
import com.plasurf.adminapi.moderation.application.port.outbound.SignEvidencePhotoUrlPort
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock

/**
 * 신고 증빙 사진의 열람 URL 서명 고르기. 서명 키가 없으면 앱은 뜨고 증빙 사진 열람만 실패한다.
 *
 * CONTRACT-GAP(#122): 증빙 URL을 서명할 계정이 정해져 있지 않다. 장소 사진용 서명 계정에는 `evidence` 버킷 권한을 주지 않으므로
 * 증빙 전용 키를 따로 받는다. 한쪽 키가 유출돼도 다른 버킷은 열 수 없다.
 */
@Configuration(proxyBeanMethods = false)
class EvidenceStorageConfig(
    @Value("\${plasurf.storage.evidence.bucket:}") private val bucket: String,
    @Value("\${plasurf.storage.evidence.hmac.access-id:}") private val accessId: String,
    @Value("\${plasurf.storage.evidence.hmac.secret:}") private val secret: String,
) {
    @Bean
    fun signEvidencePhotoUrlPort(clock: Clock): SignEvidencePhotoUrlPort =
        cloudStorageSignerOf(
            accessId = StorageSetting("ADMIN_STORAGE_EVIDENCE_HMAC_ACCESS_ID", accessId),
            secret = StorageSetting("ADMIN_STORAGE_EVIDENCE_HMAC_SECRET", secret),
            StorageSetting("ADMIN_STORAGE_EVIDENCE_BUCKET", bucket),
        )?.let { CloudStorageEvidencePhotoUrlAdapter(it, bucket, clock) } ?: UnavailableEvidencePhotoUrlAdapter()
}
