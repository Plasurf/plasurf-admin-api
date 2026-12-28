package com.plasurf.adminapi.place.application.service

import com.plasurf.adminapi.place.application.port.inbound.PlaceFilter
import com.plasurf.adminapi.place.application.port.inbound.PlacePhotoInput
import com.plasurf.adminapi.place.application.port.inbound.PlacePosition
import com.plasurf.adminapi.place.application.port.inbound.UpdatePlaceCommand
import com.plasurf.adminapi.place.application.port.outbound.FindRegionPort
import com.plasurf.adminapi.place.application.port.outbound.LoadPlacesPort
import com.plasurf.adminapi.place.application.port.outbound.LockedPlace
import com.plasurf.adminapi.place.application.port.outbound.SavePlacePhotosPort
import com.plasurf.adminapi.place.application.port.outbound.SavePlacesPort
import com.plasurf.adminapi.place.application.port.outbound.SignPlacePhotoUrlsPort
import com.plasurf.adminapi.place.domain.BusinessStatus
import com.plasurf.adminapi.place.domain.ConfirmedRegion
import com.plasurf.adminapi.place.domain.GeoPosition
import com.plasurf.adminapi.place.domain.PlaceCategoryRef
import com.plasurf.adminapi.place.domain.PlaceChanges
import com.plasurf.adminapi.place.domain.PlaceContent
import com.plasurf.adminapi.place.domain.PlaceDetail
import com.plasurf.adminapi.place.domain.PlaceOverview
import com.plasurf.adminapi.place.domain.PlacePhoto
import com.plasurf.adminapi.place.domain.PlacePhotoUpload
import com.plasurf.adminapi.place.domain.PlacePhotoUploadStatus
import com.plasurf.adminapi.place.domain.PlacePhotoUploadUnavailableException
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
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

// 저장 결과는 PlacePhotoEditingApiTest가 DB로 확인한다. 여기서는 잠금을 기다리는 사이 시간이 흐르는 경우만 본다.
class PlaceWriteServiceTest {
    private val requestedAt = Instant.parse("2026-12-28T00:00:00Z")
    private val expiresAt = requestedAt.plusSeconds(10)
    private var now = requestedAt
    private val attached = mutableListOf<UUID>()

    private val admin = AuthenticatedAdmin(UUID.randomUUID(), UUID.randomUUID(), "a@example.com", setOf(AdminRole.SUPERADMIN), Instant.MAX)
    private val upload =
        PlacePhotoUpload(UUID.randomUUID(), admin.adminId, PlacePhotoUploadStatus.READY, "places/key.webp", null, expiresAt)
    private val content =
        PlaceContent(
            name = "장소",
            description = null,
            roadAddress = null,
            lotAddress = null,
            locationDetail = null,
            position = GeoPosition(37.5, 127.0),
            businessStatus = BusinessStatus.OPERATING,
            businessStatusSource = null,
            businessStatusVerifiedAt = null,
            openedOn = null,
            openingSource = null,
            categoryCodes = setOf("cafe"),
            primaryCategoryCode = "cafe",
            labelCodes = emptySet(),
        )

    private val clock =
        object : Clock() {
            override fun getZone(): ZoneId = ZoneOffset.UTC

            override fun withZone(zone: ZoneId): Clock = this

            override fun instant(): Instant = now
        }

    private val savePlaces =
        object : SavePlacesPort {
            override suspend fun lock(placeId: UUID) = LockedPlace(content, version = 1, photos = emptyList())

            override suspend fun lockActiveCategories(codes: Set<String>) = codes

            override suspend fun lockActiveLabels(codes: Set<String>) = codes

            override suspend fun insert(
                placeId: UUID,
                content: PlaceContent,
                at: Instant,
            ) = error("쓰지 않는다")

            override suspend fun update(
                placeId: UUID,
                current: PlaceContent,
                updated: PlaceContent,
                at: Instant,
            ) = Unit

            override suspend fun saveRegion(
                placeId: UUID,
                position: GeoPosition,
                region: ConfirmedRegion,
            ) = error("쓰지 않는다")
        }

    private val transactions =
        object : TransactionPort {
            override suspend fun <T> inTransaction(block: suspend () -> T): T = block()
        }

    private val regions =
        object : FindRegionPort {
            override suspend fun regionAt(position: GeoPosition) = error("좌표가 그대로면 조회하지 않는다")
        }

    /** 업로드 행의 잠금을 [lockedAt]에 얻는다. */
    private fun savePhotos(lockedAt: Instant) =
        object : SavePlacePhotosPort {
            override suspend fun lockUploads(uploadIds: Collection<UUID>): List<PlacePhotoUpload> {
                now = lockedAt
                return listOf(upload)
            }

            override suspend fun markAttached(uploadIds: Collection<UUID>) {
                attached += uploadIds
            }

            override suspend fun replace(
                placeId: UUID,
                current: List<PlacePhoto>,
                updated: List<PlacePhoto>,
                at: Instant,
            ) = Unit
        }

    private val loadPlaces =
        object : LoadPlacesPort {
            override suspend fun findPage(
                filter: PlaceFilter,
                after: PlacePosition?,
                count: Int,
            ) = error("쓰지 않는다")

            override suspend fun primaryPhotoKeysOf(placeIds: Collection<UUID>) = error("쓰지 않는다")

            override suspend fun detailOf(placeId: UUID): PlaceDetail {
                val category = PlaceCategoryRef("cafe", "카페", "coffee")
                return PlaceDetail(
                    overview =
                        PlaceOverview(
                            id = placeId,
                            name = content.name,
                            roadAddress = null,
                            lotAddress = null,
                            region = null,
                            position = content.position,
                            primaryCategory = category,
                            businessStatus = content.businessStatus,
                            businessStatusVerifiedAt = null,
                        ),
                    description = null,
                    locationDetail = null,
                    categories = listOf(category),
                    labels = emptyList(),
                    photos = emptyList(),
                    version = 2,
                    updatedAt = now,
                    businessStatusSource = null,
                    openedOn = null,
                    openingSource = null,
                )
            }
        }

    private fun attachWhenLockedAt(lockedAt: Instant) {
        now = requestedAt
        val service =
            PlaceWriteService(
                savePlaces = savePlaces,
                savePhotos = savePhotos(lockedAt),
                loadPlaces = loadPlaces,
                photoUrls =
                    object : SignPlacePhotoUrlsPort {
                        override suspend fun urlsOf(storageKeys: Collection<String>) = storageKeys.associateWith { it }
                    },
                regions = PlaceRegionConfirmation(regions, savePlaces, transactions),
                transactions = transactions,
                clock = clock,
            )
        val photos = listOf(PlacePhotoInput.Upload(upload.id, source = null))
        runBlocking { service.update(UpdatePlaceCommand(admin, UUID.randomUUID(), "1", PlaceChanges(), photos)) }
    }

    @Test
    @DisplayName("업로드의 기한은 요청한 시각이 아니라 행을 잠근 시각으로 본다. 만료 직전이면 연결하고, 만료 시각이면 거절한다")
    fun checksExpiryAfterLocking() {
        assertThatThrownBy { attachWhenLockedAt(expiresAt) }.isInstanceOf(PlacePhotoUploadUnavailableException::class.java)
        assertThat(attached).isEmpty()

        attachWhenLockedAt(expiresAt.minusNanos(1000))
        assertThat(attached).containsExactly(upload.id)
    }
}
