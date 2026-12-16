package com.plasurf.adminapi.moderation.application.service

import com.plasurf.adminapi.audit.application.port.inbound.AuditActor
import com.plasurf.adminapi.audit.application.port.inbound.AuditDetails
import com.plasurf.adminapi.audit.application.port.inbound.AuditTarget
import com.plasurf.adminapi.audit.application.port.inbound.AuditTargetType
import com.plasurf.adminapi.audit.application.port.inbound.RecordAuditEventCommand
import com.plasurf.adminapi.audit.application.port.inbound.RecordAuditEventUseCase
import com.plasurf.adminapi.moderation.application.port.inbound.RecordModerationActionCommand
import com.plasurf.adminapi.moderation.application.port.inbound.RecordModerationActionUseCase
import com.plasurf.adminapi.moderation.application.port.outbound.NewModerationAction
import com.plasurf.adminapi.moderation.application.port.outbound.RecordModerationActionPort
import com.plasurf.adminapi.moderation.domain.ModerationAction
import com.plasurf.adminapi.moderation.domain.ModerationActionRules
import com.plasurf.adminapi.moderation.domain.ModerationActionType
import com.plasurf.adminapi.moderation.domain.ModerationConflictException
import com.plasurf.adminapi.moderation.domain.ModerationInvalidException
import com.plasurf.adminapi.moderation.domain.ReportTargetType
import com.plasurf.adminapi.shared.auth.AdminPermission
import com.plasurf.adminapi.shared.error.FieldError
import com.plasurf.adminapi.shared.persistence.TransactionPort
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * 노출 제한·해제 기록. 근거: plasurf-docs design/api/admin.md "노출 제한 또는 해제 기록", "조치 응답 형식",
 * design/data-model.md `moderation_actions`, `moderation_action_reports`, policies/product-policy.md "관리자 조치와 근거"
 *
 * - 권한(SUPERADMIN)을 먼저 보고, 판단 근거를 정규화·검사한다.
 * - 한 트랜잭션에서 대상별 잠금을 잡은 뒤 근거 신고·대상 상태·원래 제한을 확인하고, 조치·근거 연결·감사 이벤트를 함께 쓴다.
 * - 해제는 원래 제한에 종료 시각과 보관 기한(종료 + 90일)을 기록하고, 해제 행에 같은 기한을 둔다.
 * 판단 근거 원문은 로그·감사 이벤트에 넣지 않는다(감사는 조치 ID로 가리킨다).
 */
@Service
class ModerationActionService(
    private val actions: RecordModerationActionPort,
    private val audit: RecordAuditEventUseCase,
    private val transactions: TransactionPort,
    private val clock: Clock,
) : RecordModerationActionUseCase {
    override suspend fun record(command: RecordModerationActionCommand): ModerationAction {
        command.actor.requirePermission(AdminPermission.OPERATE)
        val reason = ModerationActionRules.reasonOf(command.reason)
        return transactions.inTransaction {
            val now = Instant.now(clock).truncatedTo(ChronoUnit.MICROS)
            actions.lockTarget(command.target)
            val reports = linkableReports(command, now)
            val action =
                when (command.actionType) {
                    ModerationActionType.RESTRICT_VISIBILITY -> restrict(command, reason, now)
                    ModerationActionType.RELEASE_VISIBILITY -> release(command, reason, now)
                }
            actions.insertAction(action)
            actions.linkReports(action.id, reports)
            audit.record(
                RecordAuditEventCommand(
                    occurredAt = now,
                    actor = AuditActor.admin(command.actor.adminId),
                    target = AuditTarget(auditTargetType(command.target.type), command.target.id),
                    details =
                        when (action.actionType) {
                            ModerationActionType.RESTRICT_VISIBILITY -> {
                                AuditDetails.ModerationVisibilityRestricted(action.id, action.subjectProfileId, reports.sorted())
                            }

                            ModerationActionType.RELEASE_VISIBILITY -> {
                                AuditDetails.ModerationVisibilityReleased(
                                    action.id,
                                    checkNotNull(action.reversesActionId),
                                    action.subjectProfileId,
                                    reports.sorted(),
                                )
                            }
                        },
                ),
            )
            ModerationAction(
                id = action.id,
                target = action.target,
                actionType = action.actionType,
                reason = action.reason,
                reportIds = reports.sorted(),
                reversesActionId = action.reversesActionId,
                createdAt = action.createdAt,
                endedAt = null,
                retainUntil = action.retainUntil,
            )
        }
    }

    // 이름이 같아도 문자열로 바꾸지 않는다. 한쪽 종류가 늘면 여기서 컴파일 오류가 나야 한다.
    private fun auditTargetType(type: ReportTargetType): AuditTargetType =
        when (type) {
            ReportTargetType.PROFILE -> AuditTargetType.PROFILE
            ReportTargetType.POST -> AuditTargetType.POST
            ReportTargetType.REPRESENTATIVE_REVIEW -> AuditTargetType.REPRESENTATIVE_REVIEW
        }

    /** 보관 중이고 이 조치의 근거로 연결할 수 있는 신고만 받는다. 하나라도 아니면 `400 MODERATION_INVALID`·`reportIds`. */
    private suspend fun linkableReports(
        command: RecordModerationActionCommand,
        now: Instant,
    ): List<UUID> {
        if (command.reportIds.isEmpty()) return emptyList()
        val retained = actions.retainedReports(command.reportIds, now)
        val linkable = retained.size == command.reportIds.size && retained.all { ModerationActionRules.linkable(command.target, it) }
        if (!linkable) throw ModerationInvalidException(FieldError("reportIds", "NOT_LINKABLE"))
        return retained.map { it.id }
    }

    // CONTRACT-GAP(#66): 한 번도 없던 대상도 삭제된 대상과 같게 409다. 영구 삭제한 게시글은 행이 없어 구분할 수 없다.
    private suspend fun restrict(
        command: RecordModerationActionCommand,
        reason: String,
        now: Instant,
    ): NewModerationAction {
        val subject = actions.subjectProfileOf(command.target) ?: throw ModerationConflictException()
        if (actions.activeRestrictionOf(command.target) != null) throw ModerationConflictException()
        return NewModerationAction(
            id = UUID.randomUUID(),
            target = command.target,
            subjectProfileId = subject,
            actionType = ModerationActionType.RESTRICT_VISIBILITY,
            reason = reason,
            actorAdminId = command.actor.adminId,
            reversesActionId = null,
            createdAt = now,
            retainUntil = null,
        )
    }

    private suspend fun release(
        command: RecordModerationActionCommand,
        reason: String,
        now: Instant,
    ): NewModerationAction {
        val reversesId = checkNotNull(command.reversesActionId) { "해제에는 원래 제한 ID가 필요하다(입력 검사)" }
        val original = actions.findActionForUpdate(reversesId)
        if (original == null || original.target != command.target || original.actionType != ModerationActionType.RESTRICT_VISIBILITY) {
            throw ModerationInvalidException(FieldError("reversesActionId", "NOT_FOUND"))
        }
        if (original.endedAt != null) throw ModerationConflictException()
        val retainUntil = now.plus(ModerationActionRules.RETENTION_AFTER_END)
        actions.endRestriction(original.id, now, retainUntil)
        return NewModerationAction(
            id = UUID.randomUUID(),
            target = command.target,
            subjectProfileId = original.subjectProfileId,
            actionType = ModerationActionType.RELEASE_VISIBILITY,
            reason = reason,
            actorAdminId = command.actor.adminId,
            reversesActionId = original.id,
            createdAt = now,
            retainUntil = retainUntil,
        )
    }
}
