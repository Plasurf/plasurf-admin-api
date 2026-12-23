package com.plasurf.adminapi.account.application.service

import com.plasurf.adminapi.account.application.port.inbound.AdminAccountSummaryResult
import com.plasurf.adminapi.account.application.port.inbound.GetAdminAccountQuery
import com.plasurf.adminapi.account.application.port.inbound.GetAdminAccountUseCase
import com.plasurf.adminapi.account.application.port.inbound.InviteAdminCommand
import com.plasurf.adminapi.account.application.port.inbound.InviteAdminUseCase
import com.plasurf.adminapi.account.application.port.inbound.ReissueAdminInvitationCommand
import com.plasurf.adminapi.account.application.port.inbound.ReissueAdminInvitationUseCase
import com.plasurf.adminapi.account.application.port.outbound.AdminInvitationsPort
import com.plasurf.adminapi.account.application.port.outbound.ChangeAdminRolesPort
import com.plasurf.adminapi.account.application.port.outbound.InvitationMailPort
import com.plasurf.adminapi.account.domain.AdminAccountNotFoundException
import com.plasurf.adminapi.account.domain.AdminAccountStatus
import com.plasurf.adminapi.account.domain.AdminEmailInUseException
import com.plasurf.adminapi.account.domain.AdminInvitationRules
import com.plasurf.adminapi.account.domain.AdminNotInvitedException
import com.plasurf.adminapi.account.domain.AdminRoleChangeRules
import com.plasurf.adminapi.account.domain.InvitationDelivery
import com.plasurf.adminapi.account.domain.InvitationSettlement
import com.plasurf.adminapi.account.domain.RoleChange
import com.plasurf.adminapi.audit.application.port.inbound.AuditActor
import com.plasurf.adminapi.audit.application.port.inbound.AuditDetails
import com.plasurf.adminapi.audit.application.port.inbound.AuditTarget
import com.plasurf.adminapi.audit.application.port.inbound.RecordAuditEventCommand
import com.plasurf.adminapi.audit.application.port.inbound.RecordAuditEventUseCase
import com.plasurf.adminapi.auth.application.port.inbound.HashPasswordUseCase
import com.plasurf.adminapi.shared.auth.AdminPermission
import com.plasurf.adminapi.shared.auth.AdminPermissionDeniedException
import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.shared.auth.AuthenticatedAdmin
import com.plasurf.adminapi.shared.mail.MailDeliveryStatus
import com.plasurf.adminapi.shared.persistence.TransactionPort
import com.plasurf.adminapi.shared.token.IssuedOneTimeToken
import com.plasurf.adminapi.shared.token.OneTimeToken
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * 관리자 초대와 초대 링크 재발급.
 * 근거: plasurf-docs design/api/admin.md "관리자 초대", "관리자 초대 링크 재발급", design/authentication.md "초대와 활성화",
 * design/data-model.md `admin_accounts`, `admin_account_tokens`, policies/product-policy.md "관리자 초대와 활성화"
 *
 * 1. 첫 트랜잭션: 행위자(와 재발급 대상) 계정 행을 잠그고 행위자 역할을 다시 읽어 판정한 뒤, 계정·역할·미활성 링크·`PENDING`과
 *    감사 이벤트를 쓴다(초대). 재발급은 이전 미활성 시도를 폐기하고 새 시도를 등록한다.
 * 2. 트랜잭션 밖에서 메일을 보낸다(최대 `plasurf.mail.send-timeout`). 트랜잭션을 연 채 기다리지 않는다.
 * 3. 두 번째 트랜잭션: 대상과 발급자 계정 행을 잠그고, 최근 시도인지·계정 상태·발급자 초대 권한·확인 시한을 다시 본 뒤 링크
 *    활성화와 발송 결과를 함께 쓴다([AdminInvitationRules.settle]).
 *
 * 초대 수락(auth)도 대상 계정 행을 잠가, 활성화·수락·발급자 권한 변경이 서로 줄을 선다.
 * 이메일·토큰·링크는 로그·예외 메시지·감사 이벤트에 넣지 않는다.
 */
@Service
class AdminInvitationService(
    private val invitations: AdminInvitationsPort,
    private val roles: ChangeAdminRolesPort,
    private val mail: InvitationMailPort,
    private val passwords: HashPasswordUseCase,
    private val audit: RecordAuditEventUseCase,
    private val accounts: GetAdminAccountUseCase,
    private val transactions: TransactionPort,
    private val clock: Clock,
) : InviteAdminUseCase,
    ReissueAdminInvitationUseCase {
    override suspend fun invite(command: InviteAdminCommand): AdminAccountSummaryResult {
        val actorId = command.actor.adminId
        command.actor.requirePermission(AdminPermission.MANAGE_ADMINS)
        val adminId = UUID.randomUUID()
        val attemptId = UUID.randomUUID()
        val token = OneTimeToken.generate()
        // 최초 비밀번호는 아무도 모르는 무작위 값이고 해시만 저장한다(product-policy "관리자 초대와 활성화" 1).
        // 해시는 CPU를 오래 써서 트랜잭션 밖에서 만든다.
        val passwordHash = passwords.hash(OneTimeToken.generate().value)
        transactions.inTransaction {
            val actorRoles = lockAndRecheck(command.actor, adminId)
            // 새 계정은 역할이 없어 OWNER 계정 보호에 걸리지 않지만, 역할 부여와 같은 범위 규칙을 그대로 적용한다.
            command.roles.forEach { AdminRoleChangeRules.requireAllowed(actorId, actorRoles, adminId, emptySet(), it, RoleChange.GRANT) }
            val now = now()
            if (!invitations.createInvitedAccount(adminId, command.email, passwordHash, now)) throw AdminEmailInUseException()
            command.roles.forEach { roles.grant(adminId, it, actorId, now) }
            invitations.startAttempt(adminId, attemptId, token.hash, actorId, now)
            audit.record(
                RecordAuditEventCommand(
                    occurredAt = now,
                    actor = AuditActor.admin(actorId),
                    target = AuditTarget.adminAccount(adminId),
                    details = AuditDetails.AdminInvited(command.roles),
                ),
            )
        }
        deliver(adminId, command.email, attemptId, token, actorId)
        // 결과 반영은 취소와 관계없이 끝냈다. 취소된 요청이면 응답용 요약은 읽지 않는다.
        currentCoroutineContext().ensureActive()
        return accounts.get(GetAdminAccountQuery(command.actor, adminId)).summary
    }

    override suspend fun reissue(command: ReissueAdminInvitationCommand): InvitationDelivery {
        val actorId = command.actor.adminId
        command.actor.requirePermission(AdminPermission.MANAGE_ADMINS)
        val attemptId = UUID.randomUUID()
        val token = OneTimeToken.generate()
        val email =
            transactions.inTransaction {
                val actorRoles = lockAndRecheck(command.actor, command.adminId)
                val target = invitations.targetOf(command.adminId) ?: throw AdminAccountNotFoundException()
                val targetRoles = roles.activeAssignmentsOf(setOf(command.adminId))[command.adminId]?.keys.orEmpty()
                // "대상 계정에 대한 역할 변경 범위"(OpenAPI): OWNER가 아닌 관리자는 OWNER 계정의 초대를 다루지 못한다.
                AdminRoleChangeRules.requireAllowed(
                    actorId,
                    actorRoles,
                    command.adminId,
                    targetRoles,
                    AdminRole.SUPERADMIN,
                    RoleChange.GRANT,
                )
                if (target.status != AdminAccountStatus.INVITED) throw AdminNotInvitedException()
                invitations.startAttempt(command.adminId, attemptId, token.hash, actorId, now())
                target.email
            }
        return deliver(command.adminId, email, attemptId, token, actorId)
    }

    /**
     * 행위자와 [targetId] 계정 행을 잠그고 행위자 역할을 다시 읽는다. 세션 확인 뒤 역할을 잃었으면 대상 존재를 알려 주지 않고
     * `403`이다(docs/conventions.md "트랜잭션과 동시성").
     */
    private suspend fun lockAndRecheck(
        actor: AuthenticatedAdmin,
        targetId: UUID,
    ): Set<AdminRole> {
        val existing = roles.lockAccounts(setOf(actor.adminId, targetId))
        val actorRoles = roles.activeAssignmentsOf(setOf(actor.adminId))[actor.adminId]?.keys.orEmpty()
        if (actor.adminId !in existing || !AdminPermission.MANAGE_ADMINS.isGrantedTo(actorRoles)) throw AdminPermissionDeniedException()
        return actorRoles
    }

    /**
     * 메일을 보내고 결과를 반영한다. 반영한(또는 더 최근 시도가 이미 기록한) 발송 상태를 돌려준다.
     *
     * 요청이 취소돼도(관리자 웹이 연결을 끊음) 끝까지 반영한다. 메일은 이미 접수됐을 수 있는데 반영하지 않으면, 받은 사람은
     * 링크를 받았지만 링크가 활성화되지 않는다. 발송 대기는 제한 시간(5초) 안에 끝나므로 취소된 요청을 오래 붙잡지 않는다.
     */
    private suspend fun deliver(
        adminId: UUID,
        email: String,
        attemptId: UUID,
        token: IssuedOneTimeToken,
        issuerId: UUID,
    ): InvitationDelivery =
        withContext(NonCancellable) {
            val sent = send(email, token)
            settle(adminId, attemptId, sent, receivedAt = now(), issuerId)
        }

    /**
     * 발송 포트는 예외를 던지지 않기로 했지만(`InvitationMailPort`), 구현(문구 조립, 이후의 운영 발송 어댑터)에 버그가 있어도
     * 결과는 기록해야 한다. 접수됐는지 알 수 없으므로 `UNKNOWN`으로 보고 링크는 활성화하지 않는다(재발급으로 다시 보낸다).
     */
    private suspend fun send(
        email: String,
        token: IssuedOneTimeToken,
    ): MailDeliveryStatus =
        try {
            mail.send(email, token.value)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 예외 메시지에 받는 주소가 들어 있을 수 있어 종류만 남긴다.
            log.error("초대 메일 발송기가 예외를 던져 접수 미확인으로 기록한다: cause={}", e.javaClass.name)
            MailDeliveryStatus.UNKNOWN
        }

    private suspend fun settle(
        adminId: UUID,
        attemptId: UUID,
        sent: MailDeliveryStatus,
        receivedAt: Instant,
        issuerId: UUID,
    ): InvitationDelivery =
        transactions.inTransaction {
            roles.lockAccounts(setOf(adminId, issuerId))
            val attempt = invitations.attemptOf(adminId) ?: throw AdminAccountNotFoundException()
            val issuerRoles = roles.activeAssignmentsOf(setOf(issuerId))[issuerId]?.keys.orEmpty()
            val now = now()
            when (val settlement = AdminInvitationRules.settle(attempt, attemptId, sent, issuerRoles, receivedAt, now)) {
                // 더 최근 시도가 이미 PENDING 이상을 기록했다. 그 상태를 그대로 돌려준다.
                InvitationSettlement.Stale -> {
                    checkNotNull(attempt.delivery) { "최근 초대 시도에 발송 상태가 없음" }
                }

                is InvitationSettlement.Record -> {
                    if (settlement.activate) invitations.activate(adminId, attemptId, now, now.plus(AdminInvitationRules.LINK_VALIDITY))
                    invitations.recordDelivery(adminId, settlement.status, now)
                    InvitationDelivery(settlement.status, now)
                }
            }
        }

    private fun now(): Instant = Instant.now(clock).truncatedTo(ChronoUnit.MICROS)

    private companion object {
        val log: Logger = LoggerFactory.getLogger(AdminInvitationService::class.java)
    }
}
