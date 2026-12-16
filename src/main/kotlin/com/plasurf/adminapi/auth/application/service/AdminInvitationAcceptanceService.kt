package com.plasurf.adminapi.auth.application.service

import com.plasurf.adminapi.audit.application.port.inbound.AuditActor
import com.plasurf.adminapi.audit.application.port.inbound.AuditDetails
import com.plasurf.adminapi.audit.application.port.inbound.AuditTarget
import com.plasurf.adminapi.audit.application.port.inbound.RecordAuditEventCommand
import com.plasurf.adminapi.audit.application.port.inbound.RecordAuditEventUseCase
import com.plasurf.adminapi.auth.application.port.inbound.AcceptAdminInvitationCommand
import com.plasurf.adminapi.auth.application.port.inbound.AcceptAdminInvitationUseCase
import com.plasurf.adminapi.auth.application.port.inbound.AdminLinkPurpose
import com.plasurf.adminapi.auth.application.port.inbound.AdminLinkStatusResult
import com.plasurf.adminapi.auth.application.port.inbound.ValidateAdminLinkQuery
import com.plasurf.adminapi.auth.application.port.inbound.ValidateAdminLinkUseCase
import com.plasurf.adminapi.auth.application.port.outbound.AdminLinkPort
import com.plasurf.adminapi.auth.application.port.outbound.PasswordHashPort
import com.plasurf.adminapi.auth.domain.AdminPasswordPolicy
import com.plasurf.adminapi.auth.domain.InvitationLinkRules
import com.plasurf.adminapi.auth.domain.InvitationLinkState
import com.plasurf.adminapi.auth.domain.LinkInvalidException
import com.plasurf.adminapi.auth.domain.PasswordInvalidException
import com.plasurf.adminapi.shared.input.InputNormalization
import com.plasurf.adminapi.shared.persistence.TransactionPort
import com.plasurf.adminapi.shared.token.OneTimeToken
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * 초대 링크 사전 확인과 초대 수락.
 * 근거: plasurf-docs design/api/admin.md "초대·비밀번호 재설정 링크 사전 확인", "초대 수락과 비밀번호 설정",
 * design/authentication.md "초대와 활성화" 3, "관리자 링크 사전 확인", design/data-model.md `admin_account_tokens`
 *
 * 수락 순서: 링크 확인(`404`) → 비밀번호 정책(`400`, 같은 링크로 다시 제출 가능) → 해시(트랜잭션 밖, CPU를 오래 씀) →
 * 트랜잭션에서 대상·발급자 계정 행을 잠그고 링크를 다시 확인한 뒤 비밀번호 저장·`ACTIVE`·링크 소비·다른 미사용 링크 폐기·감사 이벤트.
 * 토큰·이메일·비밀번호는 로그·예외 메시지·감사 이벤트에 넣지 않는다.
 */
@Service
class AdminInvitationAcceptanceService(
    private val links: AdminLinkPort,
    private val passwords: PasswordHashPort,
    private val policy: AdminPasswordPolicy,
    private val audit: RecordAuditEventUseCase,
    private val transactions: TransactionPort,
    private val clock: Clock,
) : ValidateAdminLinkUseCase,
    AcceptAdminInvitationUseCase {
    override suspend fun validate(query: ValidateAdminLinkQuery): AdminLinkStatusResult {
        // 비밀번호 재설정 링크는 재설정 기능(#64)에서 발급한다. 그 전에는 쓸 수 있는 재설정 링크가 없으므로 계약의
        // "사용할 수 없으면 404 LINK_INVALID"대로 404다. #64에서 재설정 링크 확인으로 바꾼다.
        if (query.purpose != AdminLinkPurpose.INVITATION) throw LinkInvalidException()
        val link = transactions.inTransaction { usableInvitation(query.token) }
        return AdminLinkStatusResult(expiresAt = checkNotNull(link.expiresAt), email = link.email)
    }

    override suspend fun accept(command: AcceptAdminInvitationCommand) {
        transactions.inTransaction { usableInvitation(command.token) }
        policy.check(command.password)?.let { throw PasswordInvalidException(it) }
        val passwordHash = passwords.hash(InputNormalization.password(command.password))
        transactions.inTransaction {
            // 잠글 계정 행(대상, 발급자)을 알려고 먼저 찾기만 한다. 사용 가능 여부는 잠근 뒤에 본다: 앞선 확인 뒤
            // 링크가 폐기·사용됐거나 발급자가 권한을 잃었을 수 있다.
            val found = invitationOf(command.token)
            links.lockAccounts(setOfNotNull(found.adminId, found.issuedBy))
            val link = usableInvitation(command.token)
            val now = now()
            val revoked = links.acceptInvitation(link.adminId, link.tokenId, passwordHash, now)
            audit.record(
                RecordAuditEventCommand(
                    occurredAt = now,
                    actor = AuditActor.admin(link.adminId),
                    target = AuditTarget.adminAccount(link.adminId),
                    details = AuditDetails.AdminActivated(revokedInvitationCount = revoked),
                ),
            )
        }
    }

    /** 쓸 수 있는 초대 링크. 그 밖의 모든 실패는 `404 LINK_INVALID`다. */
    private suspend fun usableInvitation(token: String): InvitationLinkState {
        val link = invitationOf(token)
        val issuerRoles = link.issuedBy?.let { links.activeRolesOf(it) }.orEmpty()
        if (!InvitationLinkRules.usable(link, issuerRoles, now())) throw LinkInvalidException()
        return link
    }

    /** 토큰의 초대 링크. 쓸 수 있는지는 보지 않는다. 형식이 틀린 토큰은 저장소를 조회하지 않는다. */
    private suspend fun invitationOf(token: String): InvitationLinkState {
        if (!OneTimeToken.isWellFormed(token)) throw LinkInvalidException()
        return links.findInvitation(OneTimeToken.hashOf(token)) ?: throw LinkInvalidException()
    }

    private fun now(): Instant = Instant.now(clock).truncatedTo(ChronoUnit.MICROS)
}
