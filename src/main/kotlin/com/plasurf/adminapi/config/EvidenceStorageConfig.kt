package com.plasurf.adminapi.config

import com.plasurf.adminapi.moderation.adapter.outbound.storage.CloudStorageEvidencePhotoUrlAdapter
import com.plasurf.adminapi.moderation.adapter.outbound.storage.UnavailableEvidencePhotoUrlAdapter
import com.plasurf.adminapi.moderation.application.port.outbound.SignEvidencePhotoUrlPort
import com.plasurf.adminapi.shared.storage.gcs.CloudStorageAccountUrlSigner
import com.plasurf.adminapi.shared.storage.iam.IamBlobSigner
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock
import java.time.Duration

/**
 * 신고 증빙 사진의 열람 URL 서명 고르기. 서명 계정이 없으면 앱은 뜨고 증빙 사진 열람만 실패한다.
 *
 * 장소 사진용 HMAC 키가 아니라 증빙 전용 서비스 계정으로 서명한다. 실행 계정에는 그 계정으로 서명할 권한만 있다.
 * 근거: plasurf-docs infrastructure/deployment.md "신고 증빙 사진의 URL 서명"
 */
@Configuration(proxyBeanMethods = false)
class EvidenceStorageConfig {
    @Bean
    fun signEvidencePhotoUrlPort(
        @Value("\${plasurf.storage.evidence.bucket:}") bucket: String,
        @Value("\${plasurf.storage.evidence.signer-account:}") signerAccount: String,
        @Value("\${plasurf.storage.evidence.sign-timeout:5s}") signTimeout: Duration,
        clock: Clock,
    ): SignEvidencePhotoUrlPort {
        // 버킷 이름만 있는 것은 정상이다. 서명 계정보다 먼저 들어올 수 있다.
        if (signerAccount.isEmpty()) return UnavailableEvidencePhotoUrlAdapter()
        require(SERVICE_ACCOUNT.matches(signerAccount)) {
            "ADMIN_STORAGE_EVIDENCE_SIGNER_ACCOUNT는 서비스 계정 이메일(...gserviceaccount.com)이어야 한다"
        }
        require(BUCKET_NAME.matches(bucket)) { "서명 계정을 넣으면 버킷 이름(ADMIN_STORAGE_EVIDENCE_BUCKET)도 필요하다" }
        require(signTimeout.isPositive) { "ADMIN_STORAGE_EVIDENCE_SIGN_TIMEOUT은 0보다 커야 한다" }
        val signer = CloudStorageAccountUrlSigner(signerAccount, IamBlobSigner(signerAccount, signTimeout))
        return CloudStorageEvidencePhotoUrlAdapter(signer, bucket, clock)
    }

    private companion object {
        val SERVICE_ACCOUNT = Regex("[a-z0-9-]+@[a-z0-9.-]+\\.gserviceaccount\\.com")
    }
}
