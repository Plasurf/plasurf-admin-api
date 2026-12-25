package com.plasurf.adminapi.auth.application.service

import com.plasurf.adminapi.audit.application.port.inbound.AuditActor
import com.plasurf.adminapi.audit.application.port.inbound.AuditDetails
import com.plasurf.adminapi.audit.application.port.inbound.AuditTarget
import com.plasurf.adminapi.audit.application.port.inbound.RecordAuditEventCommand
import com.plasurf.adminapi.audit.application.port.inbound.RecordAuditEventUseCase
import com.plasurf.adminapi.auth.application.port.inbound.ResetAdminPasswordCommand
import com.plasurf.adminapi.auth.application.port.inbound.ResetAdminPasswordUseCase
import com.plasurf.adminapi.auth.application.port.outbound.AdminLinkPort
import com.plasurf.adminapi.auth.application.port.outbound.PasswordHashPort
import com.plasurf.adminapi.auth.application.port.outbound.PasswordResetLinkPort
import com.plasurf.adminapi.auth.domain.AdminPasswordPolicy
import com.plasurf.adminapi.auth.domain.PasswordInvalidException
import com.plasurf.adminapi.shared.input.InputNormalization
import com.plasurf.adminapi.shared.persistence.TransactionPort
import com.plasurf.adminapi.shared.time.nowInMicros
import org.springframework.stereotype.Service
import java.time.Clock

/**
 * 재설정 링크로 새 비밀번호를 정한다. 근거: plasurf-docs design/api/admin.md "관리자 비밀번호 재설정",
 * design/authentication.md "관리자 비밀번호 재설정"
 *
 * 순서는 초대 수락과 같다: 링크 확인(`404`) → 비밀번호 정책(`400`, 같은 링크로 다시 제출 가능) → 해시(트랜잭션 밖) →
 * 트랜잭션에서 계정 행을 잠그고 링크를 다시 확인한 뒤 비밀번호 저장·링크 소비·세션 폐기·감사 이벤트.
 *
 * 옛 비밀번호로 진행 중이던 로그인은 같은 계정 행을 잠가 비밀번호가 그대로인지 다시 보므로([AdminSignInService]),
 * 폐기를 피해 간 세션이 남지 않는다.
 *
 * CONTRACT-GAP(#81): 이 이메일의 로그인 실패 집계를 초기화할지 미정이라 지우지 않는다. 차단 중이면 차단이 끝나야 로그인할 수 있다.
 */
@Service
class AdminPasswordResetService(
    private val links: AdminLinkFinder,
    private val accounts: AdminLinkPort,
    private val resets: PasswordResetLinkPort,
    private val passwords: PasswordHashPort,
    private val policy: AdminPasswordPolicy,
    private val audit: RecordAuditEventUseCase,
    private val transactions: TransactionPort,
    private val clock: Clock,
) : ResetAdminPasswordUseCase {
    override suspend fun reset(command: ResetAdminPasswordCommand) {
        transactions.inTransaction { links.usablePasswordReset(command.token) }
        policy.check(command.password)?.let { throw PasswordInvalidException(it) }
        val passwordHash = passwords.hash(InputNormalization.password(command.password))
        transactions.inTransaction {
            accounts.lockAccounts(setOf(links.passwordReset(command.token).adminId))
            val link = links.usablePasswordReset(command.token)
            val now = clock.nowInMicros()
            val revokedSessions = resets.reset(link.adminId, link.tokenId, passwordHash, now)
            audit.record(
                RecordAuditEventCommand(
                    occurredAt = now,
                    actor = AuditActor.admin(link.adminId),
                    target = AuditTarget.adminAccount(link.adminId),
                    details = AuditDetails.AdminPasswordReset(revokedSessionCount = revokedSessions),
                ),
            )
        }
    }
}
