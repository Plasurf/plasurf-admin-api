package com.plasurf.adminapi.shared.persistence.exposed

import org.jetbrains.exposed.v1.core.Expression
import org.jetbrains.exposed.v1.core.ExpressionWithColumnType
import org.jetbrains.exposed.v1.core.IColumnType
import org.jetbrains.exposed.v1.core.QueryBuilder
import org.jetbrains.exposed.v1.core.TextColumnType

/**
 * `expr COLLATE "C"`. 계약이 유니코드 코드 포인트 순서(로케일과 무관)로 정한 목록에 쓴다. DB 기본 정렬 규칙(예: en_US)은 `_`를
 * 무시하고 비교해 `a_b`와 `ab`의 순서가 코드 포인트 순서와 달라지므로, 정렬과 커서 비교에 같은 식을 쓴다.
 * 근거: plasurf-docs design/api/places-and-records.md "장소 분류와 저장 아이콘 조회", design/api/admin.md "관리할 장소 검색"
 */
class CodePointOrder(
    private val expr: Expression<String>,
) : ExpressionWithColumnType<String>() {
    override val columnType: IColumnType<String> = TextColumnType()

    override fun toQueryBuilder(queryBuilder: QueryBuilder) {
        queryBuilder.append("(")
        expr.toQueryBuilder(queryBuilder)
        queryBuilder.append(" COLLATE \"C\")")
    }
}
