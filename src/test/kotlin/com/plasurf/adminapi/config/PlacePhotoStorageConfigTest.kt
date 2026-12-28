package com.plasurf.adminapi.config

import com.plasurf.adminapi.place.adapter.outbound.storage.CloudStoragePlacePhotoUploadUrlAdapter
import com.plasurf.adminapi.place.adapter.outbound.storage.CloudStoragePlacePhotoUrlAdapter
import com.plasurf.adminapi.place.adapter.outbound.storage.UnavailablePlacePhotoUploadUrlAdapter
import com.plasurf.adminapi.place.adapter.outbound.storage.UnavailablePlacePhotoUrlAdapter
import com.plasurf.adminapi.place.application.port.outbound.IssuePlacePhotoUploadUrlPort
import com.plasurf.adminapi.place.application.port.outbound.SignPlacePhotoUrlsPort
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import java.time.Clock

class PlacePhotoStorageConfigTest {
    private val runner =
        ApplicationContextRunner()
            .withUserConfiguration(PlacePhotoStorageConfig::class.java)
            .withBean(Clock::class.java, { Clock.systemUTC() })

    @Test
    @DisplayName("서명 키가 없으면 버킷 이름이 있어도 앱은 뜨고, 버킷과 키가 모두 있으면 실제로 서명한다")
    fun choosesSigner() {
        listOf(emptyArray(), arrayOf(BUCKET, UPLOADS), arrayOf(BUCKET, UPLOADS, "$ACCESS_ID=", "$SECRET=")).forEach { properties ->
            runner.withPropertyValues(*properties).run {
                assertThat(it.getBean(SignPlacePhotoUrlsPort::class.java)).isInstanceOf(UnavailablePlacePhotoUrlAdapter::class.java)
                assertThat(it.getBean(IssuePlacePhotoUploadUrlPort::class.java))
                    .isInstanceOf(UnavailablePlacePhotoUploadUrlAdapter::class.java)
            }
        }
        runner.withPropertyValues(BUCKET, UPLOADS, "$ACCESS_ID=GOOG1", "$SECRET=hidden-value").run {
            assertThat(it.getBean(SignPlacePhotoUrlsPort::class.java)).isInstanceOf(CloudStoragePlacePhotoUrlAdapter::class.java)
            assertThat(it.getBean(IssuePlacePhotoUploadUrlPort::class.java))
                .isInstanceOf(CloudStoragePlacePhotoUploadUrlAdapter::class.java)
        }
    }

    @Test
    @DisplayName("키가 하나만 있거나 공백이 섞였거나 버킷 이름이 하나라도 없으면 시작하지 않고, 메시지에 키를 남기지 않는다")
    fun rejectsIncompleteSettings() {
        listOf(
            arrayOf(BUCKET, UPLOADS, "$SECRET=hidden-value"),
            arrayOf(BUCKET, UPLOADS, "$ACCESS_ID=hidden-value"),
            arrayOf(BUCKET, UPLOADS, "$ACCESS_ID=GOOG1", "$SECRET=hidden-value x"),
            arrayOf(UPLOADS, "$ACCESS_ID=GOOG1", "$SECRET=hidden-value"),
            arrayOf(BUCKET, "$ACCESS_ID=GOOG1", "$SECRET=hidden-value"),
        ).forEach { properties ->
            runner.withPropertyValues(*properties).run {
                assertThat(it).hasFailed()
                assertThat(it.startupFailure).rootCause().hasMessageContaining("ADMIN_STORAGE_").hasMessageNotContaining("hidden-value")
            }
        }
    }

    private companion object {
        const val BUCKET = "plasurf.storage.media-bucket=plasurf-media"
        const val UPLOADS = "plasurf.storage.uploads-bucket=plasurf-uploads"
        const val ACCESS_ID = "plasurf.storage.hmac.access-id"
        const val SECRET = "plasurf.storage.hmac.secret"
    }
}
