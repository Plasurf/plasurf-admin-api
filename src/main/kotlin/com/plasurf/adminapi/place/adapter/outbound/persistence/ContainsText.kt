package com.plasurf.adminapi.place.adapter.outbound.persistence

import org.jetbrains.exposed.v1.core.Expression
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.QueryBuilder
import org.jetbrains.exposed.v1.core.TextColumnType

/**
 * NFC로 정규화한 [expr]에 [text]가 연속해서 들어 있는지. 영문 대소문자는 구분하지 않는다. [text]는 이미 NFC인 값이다.
 * 근거: plasurf-docs design/api/admin.md "관리할 장소 검색" 도로명주소. 장소명은 [ContainsPlaceName]으로 비교한다
 *
 * `LIKE` 대신 `strpos`를 써서 `%`·`_`·`\`를 이스케이프하지 않아도 입력한 글자 그대로 비교한다. `COLLATE "C"`의 `lower`는 영문만
 * 바꾸므로 DB 로케일에 따라 결과가 달라지지 않는다.
 */
internal class ContainsText(
    private val expr: Expression<out String?>,
    private val text: String,
) : Op<Boolean>() {
    override fun toQueryBuilder(queryBuilder: QueryBuilder) {
        queryBuilder.append("(strpos(lower(normalize(")
        expr.toQueryBuilder(queryBuilder)
        queryBuilder.append(", NFC) COLLATE \"C\"), lower(CAST(")
        queryBuilder.registerArgument(TextColumnType(), text)
        queryBuilder.append(" AS text) COLLATE \"C\")) > 0)")
    }
}
