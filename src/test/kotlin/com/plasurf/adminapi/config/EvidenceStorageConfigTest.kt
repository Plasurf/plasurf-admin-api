package com.plasurf.adminapi.config

import com.plasurf.adminapi.moderation.adapter.outbound.storage.CloudStorageEvidencePhotoUrlAdapter
import com.plasurf.adminapi.moderation.adapter.outbound.storage.UnavailableEvidencePhotoUrlAdapter
import com.plasurf.adminapi.moderation.application.port.outbound.SignEvidencePhotoUrlPort
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.boot.convert.ApplicationConversionService
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import java.time.Clock

class EvidenceStorageConfigTest {
    private val runner =
        // 실제 앱처럼 "5s" 같은 값을 Duration으로 바꾸도록 Spring Boot의 변환기를 쓴다.
        ApplicationContextRunner {
            AnnotationConfigApplicationContext().apply { beanFactory.conversionService = ApplicationConversionService.getSharedInstance() }
        }.withUserConfiguration(EvidenceStorageConfig::class.java)
            .withBean(Clock::class.java, { Clock.systemUTC() })

    @Test
    @DisplayName("서명 계정이 있을 때만 서명하고, 장소 사진용 HMAC 키만 있으면 그 키로 서명하지 않는다")
    fun needsSignerAccount() {
        listOf(
            emptyArray(),
            arrayOf(BUCKET),
            arrayOf(BUCKET, "plasurf.storage.hmac.access-id=GOOG1", "plasurf.storage.hmac.secret=hidden-value"),
        ).forEach { properties ->
            runner.withPropertyValues(*properties).run {
                assertThat(it.getBean(SignEvidencePhotoUrlPort::class.java)).isInstanceOf(UnavailableEvidencePhotoUrlAdapter::class.java)
            }
        }
        runner.withPropertyValues(BUCKET, SIGNER).run {
            assertThat(it.getBean(SignEvidencePhotoUrlPort::class.java)).isInstanceOf(CloudStorageEvidencePhotoUrlAdapter::class.java)
        }
    }

    @Test
    @DisplayName("버킷 이름이 없거나, 서명 계정이 서비스 계정 이메일이 아니거나, 대기 시간이 0이면 시작하지 않는다")
    fun rejectsInvalidSettings() {
        listOf(
            arrayOf(SIGNER),
            arrayOf(BUCKET, "plasurf.storage.evidence.signer-account=user@example.com"),
            arrayOf(BUCKET, "plasurf.storage.evidence.signer-account=a/b@test.iam.gserviceaccount.com"),
            arrayOf(BUCKET, SIGNER, "plasurf.storage.evidence.sign-timeout=0s"),
        ).forEach { properties ->
            runner.withPropertyValues(*properties).run {
                assertThat(it).`as`(properties.last()).hasFailed()
                assertThat(it.startupFailure).rootCause().hasMessageContaining("ADMIN_STORAGE_EVIDENCE_")
            }
        }
    }

    private companion object {
        const val BUCKET = "plasurf.storage.evidence.bucket=plasurf-evidence"
        const val SIGNER = "plasurf.storage.evidence.signer-account=evidence-signer@plasurf-test.iam.gserviceaccount.com"
    }
}
