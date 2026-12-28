package com.plasurf.adminapi.place.application.service

import com.plasurf.adminapi.place.application.port.inbound.PlaceDetailResult
import com.plasurf.adminapi.place.application.port.outbound.FindRegionPort
import com.plasurf.adminapi.place.application.port.outbound.LockedPlace
import com.plasurf.adminapi.place.application.port.outbound.SavePlacesPort
import com.plasurf.adminapi.place.domain.BusinessStatus
import com.plasurf.adminapi.place.domain.ConfirmedRegion
import com.plasurf.adminapi.place.domain.GeoPosition
import com.plasurf.adminapi.place.domain.PlaceCategoryRef
import com.plasurf.adminapi.place.domain.PlaceContent
import com.plasurf.adminapi.place.domain.PlaceDetail
import com.plasurf.adminapi.place.domain.PlaceOverview
import com.plasurf.adminapi.place.domain.PlaceRegion
import com.plasurf.adminapi.shared.persistence.TransactionPort
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

// 장소를 저장한 뒤 행정구역 저장이 실패하는 경우. 나머지는 PlaceRegionApiTest가 실제 DB로 확인한다.
class PlaceRegionConfirmationTest {
    private val category = PlaceCategoryRef("cafe", "카페", "coffee")
    private val saved =
        PlaceDetailResult(
            PlaceDetail(
                overview =
                    PlaceOverview(
                        id = UUID.randomUUID(),
                        name = "장소",
                        roadAddress = null,
                        lotAddress = null,
                        region = null,
                        position = GeoPosition(36.3, 127.3),
                        primaryCategory = category,
                        businessStatus = BusinessStatus.OPERATING,
                        businessStatusVerifiedAt = null,
                    ),
                description = null,
                locationDetail = null,
                categories = listOf(category),
                labels = emptyList(),
                photos = emptyList(),
                version = 1,
                updatedAt = Instant.EPOCH,
                businessStatusSource = null,
                openedOn = null,
                openingSource = null,
            ),
            emptyMap(),
        )

    private fun confirmWhenSavingThrows(failure: Exception): PlaceDetailResult {
        val regions =
            object : FindRegionPort {
                override suspend fun regionAt(position: GeoPosition) = ConfirmedRegion(PlaceRegion("대전광역시", "서구", "탄방동"), "25030")
            }
        val savePlaces =
            object : SavePlacesPort {
                override suspend fun lock(placeId: UUID): LockedPlace? = error("쓰지 않는다")

                override suspend fun lockActiveCategories(codes: Set<String>) = error("쓰지 않는다")

                override suspend fun lockActiveLabels(codes: Set<String>) = error("쓰지 않는다")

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
                ) = error("쓰지 않는다")

                override suspend fun saveRegion(
                    placeId: UUID,
                    position: GeoPosition,
                    region: ConfirmedRegion,
                ): Boolean = throw failure
            }
        val transactions =
            object : TransactionPort {
                override suspend fun <T> inTransaction(block: suspend () -> T): T = block()
            }
        return runBlocking { PlaceRegionConfirmation(regions, savePlaces, transactions).confirm(saved) }
    }

    @Test
    @DisplayName("행정구역을 저장하지 못해도 이미 저장한 장소로 답하고, 요청 취소는 그대로 올린다")
    fun keepsSavedPlace() {
        assertThat(confirmWhenSavingThrows(IllegalStateException("연결이 끊겼다"))).isEqualTo(saved)

        assertThatThrownBy { confirmWhenSavingThrows(CancellationException("취소")) }.isInstanceOf(CancellationException::class.java)
    }
}
