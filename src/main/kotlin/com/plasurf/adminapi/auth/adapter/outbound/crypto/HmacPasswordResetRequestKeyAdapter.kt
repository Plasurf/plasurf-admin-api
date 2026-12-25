package com.plasurf.adminapi.auth.adapter.outbound.crypto

import com.plasurf.adminapi.auth.application.port.outbound.PasswordResetRequestKeyPort
import com.plasurf.adminapi.auth.domain.PasswordResetRequestKeys
import com.plasurf.adminapi.auth.domain.PasswordResetRequestScope
import com.plasurf.adminapi.auth.domain.SourceAddress

/**
 * 재설정 요청 집계 키. HMAC 입력에 용도·인증 영역·범위를 넣는다.
 * 근거: plasurf-docs design/data-model.md `password_reset_requests`
 *
 * 키는 설정에서 받으므로 `config/PasswordResetConfig`가 만든다.
 */
class HmacPasswordResetRequestKeyAdapter(
    key: String,
) : PasswordResetRequestKeyPort {
    private val digest = HmacDigest(key, "비밀번호 재설정 요청 집계")

    override fun keysOf(
        email: String,
        source: SourceAddress,
    ) = PasswordResetRequestKeys(
        source = digest.of(inputOf(PasswordResetRequestScope.SOURCE, source.value)),
        email = digest.of(inputOf(PasswordResetRequestScope.EMAIL, email)),
    )

    private fun inputOf(
        scope: PasswordResetRequestScope,
        value: String,
    ) = "password_reset_requests:ADMIN:${scope.name}:$value"
}
