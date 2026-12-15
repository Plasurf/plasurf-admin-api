package com.plasurf.adminapi.auth.application.port.outbound

import com.plasurf.adminapi.auth.domain.AdminCredential

interface LoadAdminCredentialPort {
    /** @param email 정규화한 이메일. 대소문자를 구분하지 않는 고유 인덱스(`lower(email)`)로 찾는다. */
    suspend fun loadByEmail(email: String): AdminCredential?
}
