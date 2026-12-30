package com.plasurf.adminapi.place.adapter.outbound.persistence

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.javatime.date
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

// plasurf-infra migrations V2(테이블), V8(제약), V16(이름 정렬 인덱스)과 같은 정의. 이 저장소는 스키마를 바꾸지 않는다 (ADR 0006).
// 분류 테이블은 taxonomy 도메인도 쓰지만 목적이 달라 정의를 각자 둔다. 쓰는 열만 정의한다.

internal object PlacesTable : Table("places") {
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
    val sigunguCode = text("sigungu_code").nullable()
    val eupmyeondong = text("eupmyeondong").nullable()
    val legalDongCode = text("legal_dong_code").nullable()
    val latitude = double("latitude")
    val longitude = double("longitude")
    val adminLocationChangedAt = timestampWithTimeZone("admin_location_changed_at").nullable()
    val editVersion = long("edit_version")
    val createdAt = timestampWithTimeZone("created_at")
    val updatedAt = timestampWithTimeZone("updated_at")

    override val primaryKey = PrimaryKey(id)
}

internal object PlacePhotosTable : Table("place_photos") {
    val id = javaUUID("id")
    val placeId = javaUUID("place_id")
    val position = short("position")
    val storageKey = text("storage_key")
    val photoSource = text("source").nullable()
    val createdAt = timestampWithTimeZone("created_at")

    override val primaryKey = PrimaryKey(id)
}

internal object PlacePhotoUploadsTable : Table("place_photo_uploads") {
    val id = javaUUID("id")
    val createdByAdminId = javaUUID("created_by_admin_id")
    val status = text("status")
    val sourceStorageKey = text("source_storage_key").nullable()
    val displayStorageKey = text("display_storage_key").nullable()
    val errorCode = text("error_code").nullable()
    val uploadExpiresAt = timestampWithTimeZone("upload_expires_at")
    val unattachedExpiresAt = timestampWithTimeZone("unattached_expires_at").nullable()
    val createdAt = timestampWithTimeZone("created_at")

    override val primaryKey = PrimaryKey(id)
}

/** 파일 삭제 작업. 등록만 하고 처리는 worker가 한다. */
internal object MediaDeletionJobsTable : Table("media_deletion_jobs") {
    val id = javaUUID("id")
    val bucketCode = text("bucket_code").nullable()
    val objectKey = text("object_key")
    val status = text("status")
    val attemptCount = integer("attempt_count")
    val createdAt = timestampWithTimeZone("created_at")
    val updatedAt = timestampWithTimeZone("updated_at")

    override val primaryKey = PrimaryKey(id)
}

internal object CategoryRefsTable : Table("place_categories") {
    val id = javaUUID("id")
    val code = text("code")
    val name = text("name")
    val iconCode = text("icon_code")
    val sortOrder = integer("sort_order")
    val active = bool("active")

    override val primaryKey = PrimaryKey(id)
}

internal object CategoryLinksTable : Table("place_category_assignments") {
    val placeId = javaUUID("place_id")
    val categoryId = javaUUID("category_id")
    val isPrimary = bool("is_primary")

    override val primaryKey = PrimaryKey(placeId, categoryId)
}

internal object LabelRefsTable : Table("place_labels") {
    val id = javaUUID("id")
    val code = text("code")
    val name = text("name")
    val active = bool("active")

    override val primaryKey = PrimaryKey(id)
}

internal object LabelLinksTable : Table("place_label_assignments") {
    val placeId = javaUUID("place_id")
    val labelId = javaUUID("label_id")

    override val primaryKey = PrimaryKey(placeId, labelId)
}
