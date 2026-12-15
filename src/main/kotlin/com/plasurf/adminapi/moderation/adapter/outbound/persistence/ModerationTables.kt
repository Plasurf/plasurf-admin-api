package com.plasurf.adminapi.moderation.adapter.outbound.persistence

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.java.javaUUID

// plasurf-infra migrations V1~V5(테이블), V7(외래 키), V8(제약)과 같은 정의. 이 저장소는 스키마를 바꾸지 않는다 (ADR 0006).
// 쓰는 열만 정의한다. 회원 콘텐츠(profiles, posts, profile_places, places)는 미리보기를 만들려고 읽기만 한다.

internal object ModerationActionReportsTable : Table("moderation_action_reports") {
    val actionId = javaUUID("action_id")
    val reportId = javaUUID("report_id")

    override val primaryKey = PrimaryKey(actionId, reportId)
}

internal object PreviewProfilesTable : Table("profiles") {
    val id = javaUUID("id")
    val status = text("status")
    val username = text("username").nullable()
    val nickname = text("nickname").nullable()

    override val primaryKey = PrimaryKey(id)
}

internal object PreviewPostsTable : Table("posts") {
    val id = javaUUID("id")
    val placeId = javaUUID("place_id")

    override val primaryKey = PrimaryKey(id)
}

/** 대표 리뷰는 `profile_places` 행의 `review_id`로 가리킨다(data-model `report_snapshots` 유형별 대상 ID). */
internal object PreviewReviewsTable : Table("profile_places") {
    val id = javaUUID("id")
    val placeId = javaUUID("place_id")
    val reviewId = javaUUID("review_id").nullable()
    val rating = decimal("rating", 2, 1).nullable()

    override val primaryKey = PrimaryKey(id)
}

internal object PreviewPlacesTable : Table("places") {
    val id = javaUUID("id")
    val name = text("name")

    override val primaryKey = PrimaryKey(id)
}
