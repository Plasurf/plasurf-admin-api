package com.plasurf.adminapi.place.application.service

import com.plasurf.adminapi.place.application.port.inbound.IssuePlacePhotoUploadCommand
import com.plasurf.adminapi.place.application.port.outbound.IssuePlacePhotoUploadUrlPort
import com.plasurf.adminapi.place.application.port.outbound.LoadPlacePhotoUploadPort
import com.plasurf.adminapi.place.application.port.outbound.NewPlacePhotoUpload
import com.plasurf.adminapi.place.application.port.outbound.PhotoUploadTarget
import com.plasurf.adminapi.place.application.port.outbound.SavePlacePhotoUploadPort
import com.plasurf.adminapi.place.application.port.outbound.SignPlacePhotoUrlsPort
import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.shared.auth.AuthenticatedAdmin
import com.plasurf.adminapi.shared.persistence.TransactionPort
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

class PlacePhotoUploadServiceTest {
    private val now = Instant.parse("2026-12-28T00:00:00Z")
    private val admin = AuthenticatedAdmin(UUID.randomUUID(), UUID.randomUUID(), "a@example.com", setOf(AdminRole.SUPERADMIN), Instant.MAX)
    private val saved = mutableListOf<NewPlacePhotoUpload>()

    private fun issue(target: () -> PhotoUploadTarget) =
        runBlocking {
            PlacePhotoUploadService(
                uploadUrls =
                    object : IssuePlacePhotoUploadUrlPort {
                        override suspend fun issue(
                            storageKey: String,
                            contentType: String,
                        ) = target()
                    },
                photoUrls =
                    object : SignPlacePhotoUrlsPort {
                        override suspend fun urlsOf(storageKeys: Collection<String>): Map<String, String> = error("쓰지 않는다")
                    },
                saveUploads =
                    object : SavePlacePhotoUploadPort {
                        override suspend fun insert(upload: NewPlacePhotoUpload) {
                            saved += upload
                        }
                    },
                loadUploads =
                    object : LoadPlacePhotoUploadPort {
                        override suspend fun find(uploadId: UUID) = error("쓰지 않는다")
                    },
                transactions =
                    object : TransactionPort {
                        override suspend fun <T> inTransaction(block: suspend () -> T): T = block()
                    },
                clock = Clock.fixed(now, ZoneOffset.UTC),
            ).issue(IssuePlacePhotoUploadCommand(admin, "image/png"))
        }

    @Test
    @DisplayName("주소를 발급하면 그 만료 시각으로 업로드를 저장하고, 발급하지 못하면 저장하지 않는다")
    fun savesOnlyIssuedUpload() {
        assertThatThrownBy { issue { error("서명 실패") } }.hasMessage("서명 실패")
        assertThat(saved).isEmpty()

        val issued =
            issue { PhotoUploadTarget("https://storage.example/upload", mapOf("Content-Type" to "image/png"), now.plusSeconds(600)) }

        assertThat(issued.url).isEqualTo("https://storage.example/upload")
        assertThat(issued.headers).isEqualTo(mapOf("Content-Type" to "image/png"))
        assertThat(issued.expiresAt).isEqualTo(now.plusSeconds(600))
        val key = "places/${issued.uploadId}"
        assertThat(saved).containsExactly(NewPlacePhotoUpload(issued.uploadId, admin.adminId, key, "$key.webp", now.plusSeconds(600), now))
    }
}
