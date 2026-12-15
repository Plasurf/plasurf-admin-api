package com.plasurf.adminapi.taxonomy.adapter.inbound.web

import com.plasurf.adminapi.shared.page.CursorKey
import com.plasurf.adminapi.taxonomy.application.port.inbound.PlaceCategoryPosition
import com.plasurf.adminapi.taxonomy.application.port.inbound.PlaceLabelPosition
import com.plasurf.adminapi.taxonomy.domain.TaxonomyCode

// 카테고리·레이블 목록의 커서 정렬 위치. 필드는 이름순으로 쓴다(#57 이전 SortKeyCursorCodec과 같은 커서 문자열).
// 읽은 값을 다시 만들어 같은지는 CursorCodec이 보므로 "+1", "01" 같은 정수 표기는 여기서 따로 막지 않는다.

/** `GET /place-categories`: `sortOrder`, `code` 오름차순. `k = { code, sortOrder }` */
internal object PlaceCategoryCursorKey : CursorKey<PlaceCategoryPosition> {
    override val fields = setOf("code", "sortOrder")

    override fun fieldsOf(position: PlaceCategoryPosition) = mapOf("code" to position.code, "sortOrder" to position.sortOrder.toString())

    override fun positionOf(fields: Map<String, String>): PlaceCategoryPosition? {
        val code = TaxonomyCode.parse(fields.getValue("code")) ?: return null
        val sortOrder = fields.getValue("sortOrder").toIntOrNull() ?: return null
        return PlaceCategoryPosition(sortOrder, code.value)
    }
}

/** `GET /place-labels`: `code` 오름차순. `k = { code }` */
internal object PlaceLabelCursorKey : CursorKey<PlaceLabelPosition> {
    override val fields = setOf("code")

    override fun fieldsOf(position: PlaceLabelPosition) = mapOf("code" to position.code)

    override fun positionOf(fields: Map<String, String>): PlaceLabelPosition? =
        TaxonomyCode.parse(fields.getValue("code"))?.let { PlaceLabelPosition(it.value) }
}
