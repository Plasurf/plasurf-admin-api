package com.plasurf.adminapi.place.adapter.outbound.storage

import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

class UnavailablePlacePhotoUrlAdapterTest {
    @Test
    @DisplayName("서명을 붙이기 전에는 사진이 없는 것처럼 답하지 않고 실패하며, 객체 키를 예외 메시지에 남기지 않는다")
    fun failsInsteadOfHidingPhotos() {
        assertThatThrownBy { runBlocking { UnavailablePlacePhotoUrlAdapter().urlsOf(listOf("places/secret-key")) } }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageNotContaining("secret-key")
    }
}
