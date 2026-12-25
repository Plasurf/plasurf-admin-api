package com.plasurf.adminapi.auth.application.service

import com.plasurf.adminapi.auth.application.port.inbound.AdminLinkPurpose
import com.plasurf.adminapi.auth.application.port.inbound.AdminLinkStatusResult
import com.plasurf.adminapi.auth.application.port.inbound.ValidateAdminLinkQuery
import com.plasurf.adminapi.auth.application.port.inbound.ValidateAdminLinkUseCase
import com.plasurf.adminapi.shared.persistence.TransactionPort
import org.springframework.stereotype.Service

/**
 * 비밀번호 입력 화면을 열 때의 링크 사전 확인. 링크를 소비하지 않는다.
 * 근거: plasurf-docs design/api/admin.md "초대·비밀번호 재설정 링크 사전 확인"
 */
@Service
class AdminLinkValidationService(
    private val links: AdminLinkFinder,
    private val transactions: TransactionPort,
) : ValidateAdminLinkUseCase {
    override suspend fun validate(query: ValidateAdminLinkQuery): AdminLinkStatusResult =
        transactions.inTransaction {
            when (query.purpose) {
                AdminLinkPurpose.INVITATION -> {
                    links.usableInvitation(query.token).link.let { AdminLinkStatusResult(checkNotNull(it.expiresAt), it.email) }
                }

                // 이메일은 유효한 초대 링크에만 넣는다.
                AdminLinkPurpose.PASSWORD_RESET -> {
                    links.usablePasswordReset(query.token).link.let { AdminLinkStatusResult(checkNotNull(it.expiresAt), email = null) }
                }
            }
        }
}
