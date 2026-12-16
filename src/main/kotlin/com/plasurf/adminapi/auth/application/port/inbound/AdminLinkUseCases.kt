package com.plasurf.adminapi.auth.application.port.inbound

import java.time.Instant

/** `POST /auth/link-validations`. 링크를 소비하지 않고 쓸 수 있는지만 본다. */
interface ValidateAdminLinkUseCase {
    /** @throws com.plasurf.adminapi.auth.domain.LinkInvalidException 쓸 수 없는 링크 */
    suspend fun validate(query: ValidateAdminLinkQuery): AdminLinkStatusResult
}

/** `POST /auth/invitation-acceptances`. 최초 비밀번호를 정하고 계정을 활성화한다. */
interface AcceptAdminInvitationUseCase {
    suspend fun accept(command: AcceptAdminInvitationCommand)
}

enum class AdminLinkPurpose {
    INVITATION,
    PASSWORD_RESET,
}

data class ValidateAdminLinkQuery(
    val purpose: AdminLinkPurpose,
    val token: String,
) {
    override fun toString(): String = "ValidateAdminLinkQuery(purpose=$purpose, token=<hidden>)"
}

/** @property email 초대 링크에서만 있다 */
data class AdminLinkStatusResult(
    val expiresAt: Instant,
    val email: String?,
) {
    override fun toString(): String = "AdminLinkStatusResult(expiresAt=$expiresAt)"
}

data class AcceptAdminInvitationCommand(
    val token: String,
    val password: String,
) {
    override fun toString(): String = "AcceptAdminInvitationCommand(token=<hidden>, password=<hidden>)"
}
