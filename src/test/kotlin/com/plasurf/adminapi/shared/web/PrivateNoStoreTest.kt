package com.plasurf.adminapi.shared.web

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

class PrivateNoStoreTest {
    @Test
    @DisplayName("한 곳에서 옵션을 더해도 다음에 읽는 값은 private, no-store 그대로다")
    fun isNotSharedBetweenCallers() {
        val changed = PRIVATE_NO_STORE.noTransform()

        assertThat(changed.headerValue).contains("no-transform")
        assertThat(PRIVATE_NO_STORE.headerValue!!.split(", ")).containsExactlyInAnyOrder("private", "no-store")
    }
}
