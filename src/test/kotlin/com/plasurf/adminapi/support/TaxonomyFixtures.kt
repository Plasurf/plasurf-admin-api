package com.plasurf.adminapi.support

import kotlinx.coroutines.flow.singleOrNull
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.jetbrains.exposed.v1.r2dbc.insert
import org.jetbrains.exposed.v1.r2dbc.selectAll
import org.jetbrains.exposed.v1.r2dbc.transactions.suspendTransaction
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * DB 테스트용 카테고리·레이블·장소와 그 연결.
 *
 * 테스트끼리 DB를 함께 쓰므로 코드는 [uniqueCode]로 만든다. 장소는 연결 수를 세는 데 필요한 열만 채운다.
 */
class TaxonomyFixtures(
    private val database: R2dbcDatabase,
) {
    suspend fun createCategory(
        code: String = uniqueCode(),
        name: String = "카테고리",
        iconCode: String = "coffee",
        sortOrder: Int = 0,
        active: Boolean = true,
    ): UUID {
        val id = UUID.randomUUID()
        val at = now()
        suspendTransaction(db = database) {
            CategoriesTable.insert {
                it[CategoriesTable.id] = id
                it[CategoriesTable.code] = code
                it[CategoriesTable.name] = name
                it[CategoriesTable.iconCode] = iconCode
                it[CategoriesTable.sortOrder] = sortOrder
                it[CategoriesTable.active] = active
                it[createdAt] = at
                it[updatedAt] = at
            }
        }
        return id
    }

    suspend fun createLabel(
        code: String = uniqueCode(),
        name: String = "레이블",
        type: String? = "amenity",
        active: Boolean = true,
    ): UUID {
        val id = UUID.randomUUID()
        val at = now()
        suspendTransaction(db = database) {
            LabelsTable.insert {
                it[LabelsTable.id] = id
                it[LabelsTable.code] = code
                it[LabelsTable.name] = name
                it[LabelsTable.type] = type
                it[LabelsTable.active] = active
                it[createdAt] = at
                it[updatedAt] = at
            }
        }
        return id
    }

    /** 장소 한 건. [businessStatus]는 DB 값(`OPERATING`, `TEMPORARILY_CLOSED`, `CLOSED`)이다. */
    suspend fun createPlace(businessStatus: String = "OPERATING"): UUID {
        val id = UUID.randomUUID()
        val at = now()
        suspendTransaction(db = database) {
            PlacesTable.insert {
                it[PlacesTable.id] = id
                it[name] = "장소"
                it[PlacesTable.businessStatus] = businessStatus
                it[latitude] = 37.5665
                it[longitude] = 126.978
                it[createdAt] = at
                it[updatedAt] = at
            }
        }
        return id
    }

    suspend fun assignCategory(
        placeId: UUID,
        categoryId: UUID,
        primary: Boolean,
    ) {
        suspendTransaction(db = database) {
            CategoryAssignmentsTable.insert {
                it[CategoryAssignmentsTable.placeId] = placeId
                it[CategoryAssignmentsTable.categoryId] = categoryId
                it[isPrimary] = primary
            }
        }
    }

    suspend fun assignLabel(
        placeId: UUID,
        labelId: UUID,
    ) {
        suspendTransaction(db = database) {
            LabelAssignmentsTable.insert {
                it[LabelAssignmentsTable.placeId] = placeId
                it[LabelAssignmentsTable.labelId] = labelId
            }
        }
    }

    suspend fun storedCategory(code: String): StoredCategory? =
        suspendTransaction(db = database) {
            CategoriesTable.selectAll().where { CategoriesTable.code eq code }.singleOrNull()?.let {
                StoredCategory(
                    name = it[CategoriesTable.name],
                    description = it[CategoriesTable.description],
                    iconCode = it[CategoriesTable.iconCode],
                    sortOrder = it[CategoriesTable.sortOrder],
                    active = it[CategoriesTable.active],
                    createdAt = it[CategoriesTable.createdAt].toInstant(),
                    updatedAt = it[CategoriesTable.updatedAt].toInstant(),
                )
            }
        }

    suspend fun storedLabel(code: String): StoredLabel? =
        suspendTransaction(db = database) {
            LabelsTable.selectAll().where { LabelsTable.code eq code }.singleOrNull()?.let {
                StoredLabel(
                    name = it[LabelsTable.name],
                    description = it[LabelsTable.description],
                    type = it[LabelsTable.type],
                    active = it[LabelsTable.active],
                    createdAt = it[LabelsTable.createdAt].toInstant(),
                    updatedAt = it[LabelsTable.updatedAt].toInstant(),
                )
            }
        }

    data class StoredCategory(
        val name: String,
        val description: String?,
        val iconCode: String,
        val sortOrder: Int,
        val active: Boolean,
        val createdAt: Instant,
        val updatedAt: Instant,
    )

    data class StoredLabel(
        val name: String,
        val description: String?,
        val type: String?,
        val active: Boolean,
        val createdAt: Instant,
        val updatedAt: Instant,
    )

    // 픽스처가 직접 쓰는 테이블. 운영 정의(taxonomy 어댑터)는 internal이고 places는 아직 운영 정의가 없다.
    private object CategoriesTable : Table("place_categories") {
        val id = javaUUID("id")
        val code = text("code")
        val name = text("name")
        val description = text("description").nullable()
        val iconCode = text("icon_code")
        val sortOrder = integer("sort_order")
        val active = bool("active")
        val createdAt = timestampWithTimeZone("created_at")
        val updatedAt = timestampWithTimeZone("updated_at")
    }

    private object LabelsTable : Table("place_labels") {
        val id = javaUUID("id")
        val code = text("code")
        val name = text("name")
        val description = text("description").nullable()
        val type = text("type").nullable()
        val active = bool("active")
        val createdAt = timestampWithTimeZone("created_at")
        val updatedAt = timestampWithTimeZone("updated_at")
    }

    private object PlacesTable : Table("places") {
        val id = javaUUID("id")
        val name = text("name")
        val businessStatus = text("business_status")
        val latitude = double("latitude")
        val longitude = double("longitude")
        val createdAt = timestampWithTimeZone("created_at")
        val updatedAt = timestampWithTimeZone("updated_at")
    }

    private object CategoryAssignmentsTable : Table("place_category_assignments") {
        val placeId = javaUUID("place_id")
        val categoryId = javaUUID("category_id")
        val isPrimary = bool("is_primary")
    }

    private object LabelAssignmentsTable : Table("place_label_assignments") {
        val placeId = javaUUID("place_id")
        val labelId = javaUUID("label_id")
    }

    companion object {
        /** 테스트마다 겹치지 않는 분류 코드. 영문 소문자로 시작하고 [suffix]를 붙여도 32자를 넘지 않는다. */
        fun uniqueCode(suffix: String = ""): String =
            "t" +
                UUID
                    .randomUUID()
                    .toString()
                    .replace("-", "")
                    .take(16) + suffix

        private fun now(): OffsetDateTime =
            Instant
                .now()
                .truncatedTo(ChronoUnit.MICROS)
                .atOffset(ZoneOffset.UTC)
    }
}
