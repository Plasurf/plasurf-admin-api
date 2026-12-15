package com.plasurf.adminapi.account.application.port.inbound

import com.plasurf.adminapi.account.domain.InvitationDelivery
import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.shared.auth.AuthenticatedAdmin
import java.util.UUID

/**
 * `POST /admin-invitations`. 초대 계정·역할·링크를 만들고 메일을 보낸 뒤, 접수가 확인되면 링크를 활성화한다.
 * 메일이 실패하거나 접수를 확인하지 못해도 초대 계정은 남는다(재발급으로 다시 보낸다).
 */
interface InviteAdminUseCase {
    suspend fun invite(command: InviteAdminCommand): AdminAccountSummaryResult
}

/** `POST /admins/{adminId}/invitations`. 초대 상태인 계정에 새 링크를 보낸다. */
interface ReissueAdminInvitationUseCase {
    suspend fun reissue(command: ReissueAdminInvitationCommand): InvitationDelivery
}

/**
 * @property email 정리한 이메일(앞뒤 공백 제거·소문자)
 * @property roles 부여할 초기 역할. 하나 이상이고 부여할 수 있는 역할만 담는다(입력 검사는 inbound web 어댑터)
 */
data class InviteAdminCommand(
    val actor: AuthenticatedAdmin,
    val email: String,
    val roles: Set<AdminRole>,
) {
    override fun toString(): String = "InviteAdminCommand(actor=${actor.adminId}, roles=$roles)"
}

data class ReissueAdminInvitationCommand(
    val actor: AuthenticatedAdmin,
    val adminId: UUID,
)
