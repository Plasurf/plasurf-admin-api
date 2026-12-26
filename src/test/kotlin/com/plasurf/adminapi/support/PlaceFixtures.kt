package com.plasurf.adminapi.support

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.javatime.date
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.r2dbc.insert
import org.jetbrains.exposed.v1.r2dbc.transactions.suspendTransaction
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/** DB 테스트용 장소와 사진. 분류와 그 연결은 [TaxonomyFixtures]로 만든다. */
class PlaceFixtures {
    private val database = PostgresTestDatabase.owner
    private val taxonomy = TaxonomyFixtures()

    /** 저장할 장소 한 건. [businessStatus]는 DB 값이다. */
    data class NewPlace(
        val name: String,
        val id: UUID = UUID.randomUUID(),
        val description: String? = null,
        val businessStatus: String = "OPERATING",
        val businessStatusSource: String? = null,
        val businessStatusVerifiedAt: Instant? = null,
        val roadAddress: String? = null,
        val lotAddress: String? = null,
        val locationDetail: String? = null,
        val openedOn: LocalDate? = null,
        val openingSource: String? = null,
        val sido: String? = null,
        val sigungu: String? = null,
        val eupmyeondong: String? = null,
        val latitude: Double = 37.5665,
        val longitude: Double = 126.978,
        val version: Long = 1,
        val updatedAt: Instant = Instant.parse("2026-12-01T00:00:00Z"),
    )

    /** @param primaryCategoryId 대표 카테고리. 생략하면 새로 만든다 */
    suspend fun create(
        place: NewPlace,
        primaryCategoryId: UUID? = null,
    ): UUID {
        suspendTransaction(db = database) {
            PlacesTable.insert {
                it[id] = place.id
                it[name] = place.name
                it[description] = place.description
                it[businessStatus] = place.businessStatus
                it[businessStatusSource] = place.businessStatusSource
                it[businessStatusVerifiedAt] = place.businessStatusVerifiedAt?.atOffset(ZoneOffset.UTC)
                it[roadAddress] = place.roadAddress
                it[lotAddress] = place.lotAddress
                it[detailLocation] = place.locationDetail
                it[openedOn] = place.openedOn
                it[openingSource] = place.openingSource
                it[sido] = place.sido
                it[sigungu] = place.sigungu
                it[eupmyeondong] = place.eupmyeondong
                it[latitude] = place.latitude
                it[longitude] = place.longitude
                it[editVersion] = place.version
                it[createdAt] = place.updatedAt.atOffset(ZoneOffset.UTC)
                it[updatedAt] = place.updatedAt.atOffset(ZoneOffset.UTC)
            }
        }
        taxonomy.assignCategory(place.id, primaryCategoryId ?: taxonomy.createCategory(), primary = true)
        return place.id
    }

    suspend fun addPhoto(
        placeId: UUID,
        position: Int,
        storageKey: String,
        source: String? = null,
    ): UUID {
        val id = UUID.randomUUID()
        suspendTransaction(db = database) {
            PhotosTable.insert {
                it[PhotosTable.id] = id
                it[PhotosTable.placeId] = placeId
                it[PhotosTable.position] = position.toShort()
                it[PhotosTable.storageKey] = storageKey
                it[photoSource] = source
                it[createdAt] = Instant.parse("2026-12-01T00:00:00Z").atOffset(ZoneOffset.UTC)
            }
        }
        return id
    }

    private object PlacesTable : Table("places") {
        val id = javaUUID("id")
        val name = text("name")
        val description = text("description").nullable()
        val businessStatus = text("business_status")
        val businessStatusSource = text("business_status_source").nullable()
        val businessStatusVerifiedAt = timestampWithTimeZone("business_status_verified_at").nullable()
        val roadAddress = text("road_address").nullable()
        val lotAddress = text("lot_address").nullable()
        val detailLocation = text("detail_location").nullable()
        val openedOn = date("opened_on").nullable()
        val openingSource = text("opening_source").nullable()
        val sido = text("sido").nullable()
        val sigungu = text("sigungu").nullable()
        val eupmyeondong = text("eupmyeondong").nullable()
        val latitude = double("latitude")
        val longitude = double("longitude")
        val editVersion = long("edit_version")
        val createdAt = timestampWithTimeZone("created_at")
        val updatedAt = timestampWithTimeZone("updated_at")
    }

    private object PhotosTable : Table("place_photos") {
        val id = javaUUID("id")
        val placeId = javaUUID("place_id")
        val position = short("position")
        val storageKey = text("storage_key")
        val photoSource = text("source").nullable()
        val createdAt = timestampWithTimeZone("created_at")
    }
}
