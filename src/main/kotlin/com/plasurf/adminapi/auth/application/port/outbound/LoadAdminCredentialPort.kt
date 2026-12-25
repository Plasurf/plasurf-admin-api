package com.plasurf.adminapi.auth.application.port.outbound

import com.plasurf.adminapi.auth.domain.AdminCredential

interface LoadAdminCredentialPort {
    /** @param email 정규화한 이메일. 대소문자를 구분하지 않는 고유 인덱스(`lower(email)`)로 찾는다. */
    suspend fun loadByEmail(email: String): AdminCredential?

    /**
     * 계정 행을 잠그고, 비밀번호와 상태가 [credential]을 읽은 때와 같은지 다시 본다. 비밀번호 검증 뒤, 세션을 만들기 전에 부른다.
     * 그사이 비밀번호 재설정이 끝났으면 `false`다. 확인하지 않으면 옛 비밀번호로 만든 세션이 재설정의 세션 폐기를 피해 남는다.
     */
    suspend fun lockUnchanged(credential: AdminCredential): Boolean
}
