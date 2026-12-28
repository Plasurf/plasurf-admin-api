package com.plasurf.adminapi.config

import com.plasurf.adminapi.moderation.adapter.outbound.storage.CloudStorageEvidencePhotoUrlAdapter
import com.plasurf.adminapi.moderation.adapter.outbound.storage.UnavailableEvidencePhotoUrlAdapter
import com.plasurf.adminapi.moderation.application.port.outbound.SignEvidencePhotoUrlPort
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import java.time.Clock

class EvidenceStorageConfigTest {
    private val runner =
        ApplicationContextRunner()
            .withUserConfiguration(EvidenceStorageConfig::class.java)
            .withBean(Clock::class.java, { Clock.systemUTC() })

    @Test
    @DisplayName("증빙 전용 키와 버킷이 모두 있을 때만 서명하고, 장소 사진용 키만 있으면 그 키로 서명하지 않는다")
    fun usesOnlyItsOwnKeys() {
        listOf(
            emptyArray(),
            arrayOf(BUCKET),
            arrayOf(BUCKET, "plasurf.storage.hmac.access-id=GOOG1", "plasurf.storage.hmac.secret=hidden-value"),
        ).forEach { properties ->
            runner.withPropertyValues(*properties).run {
                assertThat(it.getBean(SignEvidencePhotoUrlPort::class.java)).isInstanceOf(UnavailableEvidencePhotoUrlAdapter::class.java)
            }
        }
        runner.withPropertyValues(BUCKET, "$ACCESS_ID=GOOG1", "$SECRET=hidden-value").run {
            assertThat(it.getBean(SignEvidencePhotoUrlPort::class.java)).isInstanceOf(CloudStorageEvidencePhotoUrlAdapter::class.java)
        }
    }

    @Test
    @DisplayName("키가 하나만 있거나 버킷 이름이 없으면 시작하지 않고, 메시지에 키를 남기지 않는다")
    fun rejectsIncompleteSettings() {
        listOf(
            arrayOf(BUCKET, "$SECRET=hidden-value"),
            arrayOf(BUCKET, "$ACCESS_ID=hidden-value"),
            arrayOf("$ACCESS_ID=GOOG1", "$SECRET=hidden-value"),
        ).forEach { properties ->
            runner.withPropertyValues(*properties).run {
                assertThat(it).hasFailed()
                assertThat(it.startupFailure)
                    .rootCause()
                    .hasMessageContaining("ADMIN_STORAGE_EVIDENCE_")
                    .hasMessageNotContaining("hidden-value")
            }
        }
    }

    private companion object {
        const val BUCKET = "plasurf.storage.evidence.bucket=plasurf-evidence"
        const val ACCESS_ID = "plasurf.storage.evidence.hmac.access-id"
        const val SECRET = "plasurf.storage.evidence.hmac.secret"
    }
}
