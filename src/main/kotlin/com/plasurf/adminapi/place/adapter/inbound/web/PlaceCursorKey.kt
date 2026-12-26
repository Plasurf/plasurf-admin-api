package com.plasurf.adminapi.place.adapter.inbound.web

import com.plasurf.adminapi.place.application.port.inbound.PlacePosition
import com.plasurf.adminapi.shared.input.InputNormalization
import com.plasurf.adminapi.shared.input.canonicalUuidOf
import com.plasurf.adminapi.shared.page.CursorKey

/** `GET /places`: 이름(코드 포인트 순), ID 오름차순. `k = { name, id }`. 이름은 저장된 값 그대로다. */
internal object PlaceCursorKey : CursorKey<PlacePosition> {
    override val fields = setOf("name", "id")

    override fun fieldsOf(position: PlacePosition) = mapOf("name" to position.name, "id" to position.id.toString())

    override fun positionOf(fields: Map<String, String>): PlacePosition? {
        // 저장할 수 없는 문자는 이름에 있을 수 없고, DB로 넘기면 서버 오류가 된다.
        val name = fields.getValue("name").takeUnless(InputNormalization::hasUnstorableCharacter) ?: return null
        val id = canonicalUuidOf(fields.getValue("id")) ?: return null
        return PlacePosition(name, id)
    }
}
