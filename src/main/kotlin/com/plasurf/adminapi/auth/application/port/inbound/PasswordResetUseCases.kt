package com.plasurf.adminapi.auth.application.port.inbound

import com.plasurf.adminapi.auth.domain.SourceAddress

/** `POST /auth/password-reset-requests`. 활성 관리자의 등록 이메일로 재설정 링크를 보낸다. */
interface RequestAdminPasswordResetUseCase {
    /**
     * 계정이 있는지, 메일을 보냈는지와 관계없이 같은 결과로 끝난다. 계정 조회와 발송은 기다리지 않는다.
     *
     * @throws com.plasurf.adminapi.auth.domain.PasswordResetRateLimitedException 접속 출처의 한도 초과
     */
    suspend fun request(command: RequestAdminPasswordResetCommand)
}

/** `POST /auth/password-resets`. 링크를 소비해 새 비밀번호를 저장하고 기존 세션을 모두 폐기한다. */
interface ResetAdminPasswordUseCase {
    suspend fun reset(command: ResetAdminPasswordCommand)
}

/** @property email 정규화한 이메일 */
data class RequestAdminPasswordResetCommand(
    val email: String,
    val source: SourceAddress,
) {
    override fun toString(): String = "RequestAdminPasswordResetCommand(<hidden>)"
}

data class ResetAdminPasswordCommand(
    val token: String,
    val password: String,
) {
    override fun toString(): String = "ResetAdminPasswordCommand(token=<hidden>, password=<hidden>)"
}
