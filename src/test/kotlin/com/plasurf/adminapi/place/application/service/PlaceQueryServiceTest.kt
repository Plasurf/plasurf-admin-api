package com.plasurf.adminapi.place.application.service

import com.plasurf.adminapi.place.application.port.inbound.GetPlaceQuery
import com.plasurf.adminapi.place.application.port.inbound.PlaceFilter
import com.plasurf.adminapi.place.application.port.inbound.PlacePosition
import com.plasurf.adminapi.place.application.port.inbound.SearchPlacesQuery
import com.plasurf.adminapi.place.application.port.outbound.LoadPlacesPort
import com.plasurf.adminapi.place.application.port.outbound.SignPlacePhotoUrlsPort
import com.plasurf.adminapi.place.domain.BusinessStatus
import com.plasurf.adminapi.place.domain.GeoPosition
import com.plasurf.adminapi.place.domain.PlaceCategoryRef
import com.plasurf.adminapi.place.domain.PlaceDetail
import com.plasurf.adminapi.place.domain.PlaceOverview
import com.plasurf.adminapi.place.domain.PlacePhoto
import com.plasurf.adminapi.shared.auth.AdminPermissionDeniedException
import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.shared.auth.AuthenticatedAdmin
import com.plasurf.adminapi.shared.page.PageLimit
import com.plasurf.adminapi.shared.persistence.TransactionPort
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

class PlaceQueryServiceTest {
    private val calls = mutableListOf<String>()
    private var inTransaction = false

    private val transactions =
        object : TransactionPort {
            override suspend fun <T> inTransaction(block: suspend () -> T): T {
                inTransaction = true
                return try {
                    block()
                } finally {
                    inTransaction = false
                }
            }
        }

    private val overview =
        PlaceOverview(
            id = UUID.randomUUID(),
            name = "장소",
            roadAddress = null,
            lotAddress = null,
            region = null,
            position = GeoPosition(37.5, 127.0),
            primaryCategory = PlaceCategoryRef("cafe", "카페", "coffee"),
            businessStatus = BusinessStatus.OPERATING,
            businessStatusVerifiedAt = null,
        )
    private val photo = PlacePhoto(UUID.randomUUID(), "key", null)

    private val places =
        object : LoadPlacesPort {
            override suspend fun findPage(
                filter: PlaceFilter,
                after: PlacePosition?,
                count: Int,
            ) = listOf(overview).also { record("목록") }

            override suspend fun primaryPhotoKeysOf(placeIds: Collection<UUID>) =
                placeIds.associateWith { photo.storageKey }.also { record("대표 사진") }

            override suspend fun detailOf(placeId: UUID) =
                PlaceDetail(
                    overview = overview,
                    description = null,
                    locationDetail = null,
                    categories = listOf(overview.primaryCategory),
                    labels = emptyList(),
                    photos = listOf(photo),
                    version = 1,
                    updatedAt = Instant.EPOCH,
                    businessStatusSource = null,
                    openedOn = null,
                    openingSource = null,
                ).also { record("상세") }
        }

    private val signer =
        object : SignPlacePhotoUrlsPort {
            override suspend fun urlsOf(storageKeys: Collection<String>) = storageKeys.associateWith { "signed:$it" }.also { record("서명") }
        }

    private val service = PlaceQueryService(places, signer, transactions)

    private fun record(call: String) {
        calls += if (inTransaction) "$call(트랜잭션 안)" else call
    }

    private fun actor(vararg roles: AdminRole) =
        AuthenticatedAdmin(UUID.randomUUID(), UUID.randomUUID(), "a@example.com", roles.toSet(), Instant.MAX)

    private fun searchBy(actor: AuthenticatedAdmin) =
        runBlocking { service.search(SearchPlacesQuery(actor, PlaceFilter(null, null, null), null, PageLimit.parse(null))) }

    private fun getBy(actor: AuthenticatedAdmin) = runBlocking { service.get(GetPlaceQuery(actor, overview.id)) }

    @Test
    @DisplayName("사진 URL은 장소를 읽은 트랜잭션이 끝난 뒤에 서명한다")
    fun signsOutsideTransaction() {
        assertThat(searchBy(actor(AdminRole.SUPERADMIN)).items.single().photoUrl).isEqualTo("signed:key")
        assertThat(calls).containsExactly("목록(트랜잭션 안)", "대표 사진(트랜잭션 안)", "서명")

        calls.clear()
        assertThat(getBy(actor(AdminRole.SUPERADMIN)).photoUrls).isEqualTo(mapOf(photo.id to "signed:key"))
        assertThat(calls).containsExactly("상세(트랜잭션 안)", "서명")
    }

    @Test
    @DisplayName("SUPERADMIN이 아니면 OWNER라도 장소를 읽지 않고 거절한다")
    fun rejectsBeforeReading() {
        listOf(actor(), actor(AdminRole.OWNER)).forEach { actor ->
            assertThatThrownBy { searchBy(actor) }.isInstanceOf(AdminPermissionDeniedException::class.java)
            assertThatThrownBy { getBy(actor) }.isInstanceOf(AdminPermissionDeniedException::class.java)
        }
        assertThat(calls).isEmpty()
    }
}
