package com.plasurf.adminapi.account.application.service

import com.plasurf.adminapi.account.application.port.inbound.ChangeAdminRoleCommand
import com.plasurf.adminapi.account.application.port.inbound.GrantAdminRoleUseCase
import com.plasurf.adminapi.account.application.port.inbound.RevokeAdminRoleUseCase
import com.plasurf.adminapi.account.application.port.outbound.ChangeAdminRolesPort
import com.plasurf.adminapi.account.domain.AdminAccountNotFoundException
import com.plasurf.adminapi.account.domain.AdminRoleChangeRules
import com.plasurf.adminapi.account.domain.RoleChange
import com.plasurf.adminapi.audit.application.port.inbound.AuditActor
import com.plasurf.adminapi.audit.application.port.inbound.AuditDetails
import com.plasurf.adminapi.audit.application.port.inbound.AuditTarget
import com.plasurf.adminapi.audit.application.port.inbound.RecordAuditEventCommand
import com.plasurf.adminapi.audit.application.port.inbound.RecordAuditEventUseCase
import com.plasurf.adminapi.shared.auth.AdminPermission
import com.plasurf.adminapi.shared.auth.AdminPermissionDeniedException
import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.shared.persistence.TransactionPort
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * 관리자 역할 부여·해제. 근거: plasurf-docs design/api/admin.md "관리자 역할 부여", "관리자 역할 해제",
 * policies/product-policy.md "관리자 계정과 역할", "초대 발급자의 권한 변경", design/data-model.md `admin_role_assignments`
 *
 * - 판정 순서: 관리자 관리 권한 → 대상 존재(`404`) → 대상 범위(`403`). 권한 없는 관리자에게 계정 존재를 드러내지 않는다.
 * - 행위자와 대상 계정 행을 잠근 뒤 둘의 역할을 새로 읽어 판정한다. 세션 확인 뒤 다른 요청이 역할을 바꿨어도 낡은 역할로
 *   판정하지 않는다. 같은 대상에 대한 동시 요청은 이 잠금으로 줄을 선다.
 * - 역할 행 변경, 초대 링크 폐기, 감사 이벤트를 한 트랜잭션에서 커밋한다 (REVIEW.md R-05).
 * - 실제로 바뀐 경우만 감사 이벤트를 남긴다.
 */
@Service
class AdminRoleChangeService(
    private val roles: ChangeAdminRolesPort,
    private val audit: RecordAuditEventUseCase,
    private val transactions: TransactionPort,
    private val clock: Clock,
) : GrantAdminRoleUseCase,
    RevokeAdminRoleUseCase {
    override suspend fun grant(command: ChangeAdminRoleCommand) =
        change(command, RoleChange.GRANT) { targetAssignments, now ->
            if (command.role in targetAssignments) return@change
            val assignmentId = roles.grant(command.adminId, command.role, command.actor.adminId, now)
            record(command, now, AuditDetails.AdminRoleGranted(command.role, assignmentId))
        }

    override suspend fun revoke(command: ChangeAdminRoleCommand) =
        change(command, RoleChange.REVOKE) { targetAssignments, now ->
            val assignmentId = targetAssignments[command.role] ?: return@change
            roles.revoke(assignmentId, command.actor.adminId, now)
            val revokedInvitations =
                if (AdminRoleChangeRules.losesInvitePermission(targetAssignments.keys, command.role)) {
                    roles.revokeUnusedInvitationsIssuedBy(command.adminId, now)
                } else {
                    0
                }
            record(command, now, AuditDetails.AdminRoleRevoked(command.role, assignmentId, revokedInvitations))
        }

    private suspend fun change(
        command: ChangeAdminRoleCommand,
        change: RoleChange,
        apply: suspend (targetAssignments: Map<AdminRole, UUID>, now: Instant) -> Unit,
    ) {
        val actorId = command.actor.adminId
        command.actor.requirePermission(AdminPermission.MANAGE_ADMINS)
        transactions.inTransaction {
            val existing = roles.lockAccounts(setOf(actorId, command.adminId))
            val assignments = roles.activeAssignmentsOf(existing)
            val actorRoles = assignments[actorId]?.keys.orEmpty()
            // 잠근 뒤 다시 본다. 세션 확인 뒤 역할을 잃었으면 대상 존재를 알려 주지 않고 403이다.
            if (actorId !in existing || !AdminPermission.MANAGE_ADMINS.isGrantedTo(actorRoles)) {
                throw AdminPermissionDeniedException()
            }
            if (command.adminId !in existing) throw AdminAccountNotFoundException()
            val targetAssignments = assignments[command.adminId].orEmpty()
            AdminRoleChangeRules.requireAllowed(actorId, actorRoles, command.adminId, targetAssignments.keys, command.role, change)
            apply(targetAssignments, Instant.now(clock).truncatedTo(ChronoUnit.MICROS))
        }
    }

    private suspend fun record(
        command: ChangeAdminRoleCommand,
        now: Instant,
        details: AuditDetails,
    ) {
        audit.record(
            RecordAuditEventCommand(
                occurredAt = now,
                actor = AuditActor.admin(command.actor.adminId),
                target = AuditTarget.adminAccount(command.adminId),
                details = details,
            ),
        )
    }
}
