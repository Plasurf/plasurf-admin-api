package com.plasurf.adminapi.place.adapter.inbound.web

import com.plasurf.adminapi.place.application.port.inbound.PlacePosition
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.UUID

class PlaceCursorKeyTest {
    @Test
    @DisplayName("이름을 저장된 그대로 되돌리고, 저장할 수 없는 문자가 든 이름과 표준형이 아닌 ID는 잘못된 커서다")
    fun readsOnlyPossiblePositions() {
        val position = PlacePosition(" 이름 \"따옴표\" ", UUID.randomUUID())
        assertThat(PlaceCursorKey.positionOf(PlaceCursorKey.fieldsOf(position))).isEqualTo(position)

        assertThat(PlaceCursorKey.positionOf(mapOf("name" to "a\u0000", "id" to position.id.toString()))).isNull()
        assertThat(PlaceCursorKey.positionOf(mapOf("name" to "a", "id" to "1-1-1-1-1"))).isNull()
    }
}
