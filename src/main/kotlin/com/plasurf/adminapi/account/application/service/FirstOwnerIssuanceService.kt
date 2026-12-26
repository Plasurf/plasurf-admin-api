package com.plasurf.adminapi.account.application.service

import com.plasurf.adminapi.account.application.port.inbound.FirstOwnerOutcome
import com.plasurf.adminapi.account.application.port.inbound.IssueFirstOwnerCommand
import com.plasurf.adminapi.account.application.port.inbound.IssueFirstOwnerResult
import com.plasurf.adminapi.account.application.port.inbound.IssueFirstOwnerUseCase
import com.plasurf.adminapi.account.application.port.outbound.AdminInvitationsPort
import com.plasurf.adminapi.account.application.port.outbound.ChangeAdminRolesPort
import com.plasurf.adminapi.account.application.port.outbound.LoadFirstOwnerStatePort
import com.plasurf.adminapi.account.domain.AdminAccountStatus
import com.plasurf.adminapi.account.domain.FirstOwnerRules
import com.plasurf.adminapi.account.domain.FirstOwnerState
import com.plasurf.adminapi.account.domain.FirstOwnerStep
import com.plasurf.adminapi.account.domain.InvitationDeliveryStatus
import com.plasurf.adminapi.audit.application.port.inbound.AuditActor
import com.plasurf.adminapi.audit.application.port.inbound.AuditDetails
import com.plasurf.adminapi.audit.application.port.inbound.AuditTarget
import com.plasurf.adminapi.audit.application.port.inbound.RecordAuditEventCommand
import com.plasurf.adminapi.audit.application.port.inbound.RecordAuditEventUseCase
import com.plasurf.adminapi.auth.application.port.inbound.HashPasswordUseCase
import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.shared.persistence.TransactionPort
import com.plasurf.adminapi.shared.time.nowInMicros
import com.plasurf.adminapi.shared.token.OneTimeToken
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.util.UUID

/**
 * 최초 OWNER 발급과 재실행. 다시 실행해도 OWNER 계정은 하나이고, 필요할 때만 메일을 보낸다([FirstOwnerRules]).
 * 근거: plasurf-docs infrastructure/initial-setup.md, design/authentication.md "초대와 활성화",
 * design/data-model.md `admin_role_assignments`, `admin_account_tokens`, `audit_outbox`
 *
 * 관리자 초대와 같은 순서다. 첫 트랜잭션에서 계정·역할·미활성 링크·`PENDING`·감사 이벤트를 쓰고, 트랜잭션 밖에서 메일을 보낸 뒤
 * 결과를 반영한다([InvitationSender]). 시스템 발급이라 역할 부여자와 링크 발급자를 비우고, 발급자 권한 확인을 생략한다.
 */
@Service
class FirstOwnerIssuanceService(
    private val states: LoadFirstOwnerStatePort,
    private val invitations: AdminInvitationsPort,
    private val roles: ChangeAdminRolesPort,
    private val sender: InvitationSender,
    private val passwords: HashPasswordUseCase,
    private val audit: RecordAuditEventUseCase,
    private val transactions: TransactionPort,
    private val clock: Clock,
) : IssueFirstOwnerUseCase {
    override suspend fun issue(command: IssueFirstOwnerCommand): IssueFirstOwnerResult {
        val attemptId = UUID.randomUUID()
        val token = OneTimeToken.generate()
        // 해시는 CPU를 오래 써서 트랜잭션 밖에서 만든다. 계정을 만들지는 잠근 뒤에야 알 수 있어, 쓰지 않더라도 미리 만든다.
        val passwordHash = passwords.hash(OneTimeToken.generate().value)
        val prepared =
            transactions.inTransaction {
                states.lockIssuance()
                val accountId = states.accountIdOf(command.email)
                // 초대 수락과 발송 결과 반영도 계정 행을 잠근다. 잠근 뒤 상태를 읽어야 그 사이 바뀐 상태로 판정하지 않는다.
                accountId?.let { roles.lockAccounts(setOf(it)) }
                val now = clock.nowInMicros()
                when (val step = FirstOwnerRules.next(stateOf(accountId, now), command.reissue, now)) {
                    FirstOwnerStep.Create -> {
                        val adminId = UUID.randomUUID()
                        // 일반 초대가 그 사이 같은 이메일의 계정을 만들었으면 아무것도 쓰지 않고 중단한다.
                        if (invitations.createInvitedAccount(adminId, command.email, passwordHash, now)) {
                            grantOwner(adminId, now)
                            // 접수 시한은 시도 저장부터 센다. 위의 저장이 걸린 시간을 넣지 않게 시각을 새로 읽는다.
                            val startedAt = clock.nowInMicros()
                            invitations.startAttempt(adminId, attemptId, token.hash, issuedBy = null, startedAt)
                            Prepared.Send(adminId, startedAt)
                        } else {
                            stopped(FirstOwnerOutcome.EMAIL_IN_USE)
                        }
                    }

                    is FirstOwnerStep.Reissue -> {
                        invitations.startAttempt(step.adminId, attemptId, token.hash, issuedBy = null, now)
                        Prepared.Send(step.adminId, now)
                    }

                    FirstOwnerStep.AlreadyActive -> {
                        stopped(FirstOwnerOutcome.ALREADY_ACTIVE, accountId)
                    }

                    FirstOwnerStep.LinkStillValid -> {
                        stopped(FirstOwnerOutcome.LINK_STILL_VALID, accountId)
                    }

                    FirstOwnerStep.DeliveryInProgress -> {
                        stopped(FirstOwnerOutcome.DELIVERY_IN_PROGRESS, accountId)
                    }

                    FirstOwnerStep.OwnerIsAnotherAccount -> {
                        stopped(FirstOwnerOutcome.OWNER_IS_ANOTHER_ACCOUNT)
                    }

                    FirstOwnerStep.EmailInUse -> {
                        stopped(FirstOwnerOutcome.EMAIL_IN_USE)
                    }
                }
            }
        return when (prepared) {
            is Prepared.Stop -> {
                prepared.result
            }

            is Prepared.Send -> {
                val delivered = sender.deliver(prepared.adminId, command.email, attemptId, token, prepared.startedAt, issuerId = null)
                val outcome = if (delivered.linkActivated) FirstOwnerOutcome.INVITATION_SENT else notActivated(prepared.adminId, delivered)
                IssueFirstOwnerResult(outcome, prepared.adminId)
            }
        }
    }

    private suspend fun stateOf(
        accountId: UUID?,
        now: Instant,
    ) = FirstOwnerState(
        ownerId = states.activeOwnerId(),
        account =
            accountId?.let { id ->
                val attempt = checkNotNull(invitations.attemptOf(id)) { "잠근 관리자 계정 $id 가 없음" }
                FirstOwnerState.Account(id, attempt.accountStatus, attempt.delivery, states.hasUsableInvitation(id, now))
            },
    )

    private suspend fun grantOwner(
        adminId: UUID,
        now: Instant,
    ) {
        roles.grant(adminId, AdminRole.OWNER, grantedBy = null, now)
        audit.record(
            RecordAuditEventCommand(
                occurredAt = now,
                actor = AuditActor.system(),
                target = AuditTarget.adminAccount(adminId),
                details = AuditDetails.AdminInvited(setOf(AdminRole.OWNER)),
            ),
        )
    }

    /** 이번 링크를 활성화하지 않았다. 보내는 동안 이전 링크로 가입했거나 더 최근 시도가 있을 수 있어 계정 상태를 다시 읽는다. */
    private suspend fun notActivated(
        adminId: UUID,
        delivered: DeliveredInvitation,
    ): FirstOwnerOutcome {
        val account = transactions.inTransaction { checkNotNull(stateOf(adminId, clock.nowInMicros()).account) }
        return when {
            account.status == AdminAccountStatus.ACTIVE -> FirstOwnerOutcome.ALREADY_ACTIVE
            delivered.delivery.status == InvitationDeliveryStatus.FAILED -> FirstOwnerOutcome.DELIVERY_FAILED
            delivered.delivery.status == InvitationDeliveryStatus.UNKNOWN -> FirstOwnerOutcome.DELIVERY_UNKNOWN
            delivered.delivery.status == InvitationDeliveryStatus.PENDING -> FirstOwnerOutcome.DELIVERY_IN_PROGRESS
            account.hasUsableLink -> FirstOwnerOutcome.LINK_STILL_VALID
            else -> FirstOwnerOutcome.LINK_NOT_ACTIVATED
        }
    }

    private fun stopped(
        outcome: FirstOwnerOutcome,
        adminId: UUID? = null,
    ) = Prepared.Stop(IssueFirstOwnerResult(outcome, adminId))

    /** 첫 트랜잭션의 결과. */
    private sealed interface Prepared {
        data class Send(
            val adminId: UUID,
            val startedAt: Instant,
        ) : Prepared

        data class Stop(
            val result: IssueFirstOwnerResult,
        ) : Prepared
    }
}
