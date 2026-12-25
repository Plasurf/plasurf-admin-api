package com.plasurf.adminapi.taxonomy.adapter.outbound.persistence

import org.jetbrains.exposed.v1.core.Expression
import org.jetbrains.exposed.v1.core.ExpressionWithColumnType
import org.jetbrains.exposed.v1.core.IColumnType
import org.jetbrains.exposed.v1.core.QueryBuilder
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.TextColumnType
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

// plasurf-infra migrations V2(테이블), V7(외래 키), V8(제약), V11(설명·타입), V18(타입 필수)과 같은 정의. 이 저장소는 스키마를 바꾸지 않는다 (ADR 0006).
// 장소 쪽(place 도메인)도 같은 테이블을 쓰게 되겠지만 목적이 달라 정의를 나누지 않고 각자 둔다. 쓰는 열만 정의한다.

internal object PlaceCategoriesTable : Table("place_categories") {
    val id = javaUUID("id")
    val code = text("code")
    val name = text("name")
    val description = text("description").nullable()
    val iconCode = text("icon_code")
    val sortOrder = integer("sort_order")
    val active = bool("active")
    val createdAt = timestampWithTimeZone("created_at")
    val updatedAt = timestampWithTimeZone("updated_at")

    override val primaryKey = PrimaryKey(id)
}

internal object PlaceCategoryAssignmentsTable : Table("place_category_assignments") {
    val placeId = javaUUID("place_id")
    val categoryId = javaUUID("category_id")
    val isPrimary = bool("is_primary")

    override val primaryKey = PrimaryKey(placeId, categoryId)
}

internal object PlaceLabelsTable : Table("place_labels") {
    val id = javaUUID("id")
    val code = text("code")
    val name = text("name")
    val description = text("description").nullable()
    val type = text("type")
    val active = bool("active")
    val createdAt = timestampWithTimeZone("created_at")
    val updatedAt = timestampWithTimeZone("updated_at")

    override val primaryKey = PrimaryKey(id)
}

internal object PlaceLabelAssignmentsTable : Table("place_label_assignments") {
    val placeId = javaUUID("place_id")
    val labelId = javaUUID("label_id")

    override val primaryKey = PrimaryKey(placeId, labelId)
}

/**
 * `expr COLLATE "C"`. 분류 코드는 코드 포인트 순서(로케일과 무관)로 정렬한다(plasurf-docs design/api/places-and-records.md
 * 분류 목록 "같으면 `code`의 코드 포인트 순서"). DB 기본 정렬 규칙(예: en_US)은 `_`를 무시하고 비교해 `a_b`와 `ab`의 순서가
 * 코드 포인트 순서와 달라지므로, 정렬과 커서 비교에 같은 식을 쓴다.
 */
internal class CodePointOrder(
    private val expr: Expression<String>,
) : ExpressionWithColumnType<String>() {
    override val columnType: IColumnType<String> = TextColumnType()

    override fun toQueryBuilder(queryBuilder: QueryBuilder) {
        queryBuilder.append("(")
        expr.toQueryBuilder(queryBuilder)
        queryBuilder.append(" COLLATE \"C\")")
    }
}
