package com.plasurf.adminapi.shared.input

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.UUID

class CanonicalUuidTest {
    @Test
    @DisplayName("표준형은 대소문자를 가리지 않고 읽는다")
    fun readsCanonicalForm() {
        val id = UUID.fromString("0f8fad5b-d9cb-469f-a165-70867728950e")

        assertThat(canonicalUuidOf(id.toString())).isEqualTo(id)
        assertThat(canonicalUuidOf(id.toString().uppercase())).isEqualTo(id)
    }

    @Test
    @DisplayName("줄임 형식, 앞뒤 공백, UUID가 아닌 값은 읽지 않는다")
    fun rejectsOtherForms() {
        listOf("", "1-1-1-1-1", "not-a-uuid", " 0f8fad5b-d9cb-469f-a165-70867728950e", "0f8fad5bd9cb469fa16570867728950e").forEach {
            assertThat(canonicalUuidOf(it)).`as`(it).isNull()
        }
    }
}
