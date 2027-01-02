package com.plasurf.adminapi.place.adapter.outbound.persistence

import com.plasurf.adminapi.shared.input.InputNormalization
import org.jetbrains.exposed.v1.core.Expression
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.QueryBuilder
import org.jetbrains.exposed.v1.core.TextColumnType

/**
 * 장소명 [name]에 검색어 [text]가 들어 있는지. 둘 다 NFC로 바꾸고 유니코드 `White_Space` 문자를 모두 지운 뒤 대소문자를 구분하지
 * 않고 비교한다. 공백을 지운 검색어가 비면 이름을 비교하지 않으므로 거짓이다. [text]는 이미 NFC인 값이다.
 * 근거: plasurf-docs design/api/places-and-records.md "장소명 비교", design/api/admin.md "관리할 장소 검색"
 *
 * `strpos`를 쓰는 이유는 [ContainsText]와 같다. 기준이 영문에 한정되지 않아 `pg_c_utf8`의 `casefold`로 비교한다. `lower`는
 * 소문자가 둘인 글자(`σ`와 `ς`)를 다르게 본다. PostgreSQL에 내장된 규칙이라 DB 로케일에 따라 결과가 달라지지 않는다.
 */
internal class ContainsPlaceName(
    private val name: Expression<String>,
    text: String,
) : Op<Boolean>() {
    private val searched = InputNormalization.withoutSpaces(text)

    override fun toQueryBuilder(queryBuilder: QueryBuilder) {
        if (searched.isEmpty()) {
            queryBuilder.append("FALSE")
            return
        }
        queryBuilder.append("(strpos(casefold(translate(normalize(")
        name.toQueryBuilder(queryBuilder)
        queryBuilder.append(", NFC), $WHITE_SPACES, '') COLLATE \"pg_c_utf8\"), casefold(CAST(")
        queryBuilder.registerArgument(TextColumnType(), searched)
        queryBuilder.append(" AS text) COLLATE \"pg_c_utf8\")) > 0)")
    }

    private companion object {
        /** 유니코드 `White_Space` 문자 25개. PostgreSQL 정규식의 `\s`는 로케일에 따라 달라져 쓰지 않는다. */
        val WHITE_SPACES: String =
            (
                listOf(0x0020, 0x0085, 0x00A0, 0x1680, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000) +
                    (0x0009..0x000D) + (0x2000..0x200A)
            ).joinToString("", prefix = "E'", postfix = "'") { "\\u%04X".format(it) }
    }
}
