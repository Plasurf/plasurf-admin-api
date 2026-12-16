package com.plasurf.adminapi.moderation.application.port.outbound

import com.plasurf.adminapi.moderation.domain.LinkableReport
import com.plasurf.adminapi.moderation.domain.ModerationActionType
import com.plasurf.adminapi.moderation.domain.ReportTarget
import java.time.Instant
import java.util.UUID

/**
 * 노출 제한·해제 쓰기. 모두 호출하는 유스케이스가 연 트랜잭션 안에서 [lockTarget] 뒤에 부른다.
 * 근거: plasurf-docs design/data-model.md `moderation_actions`, `moderation_action_reports`
 */
interface RecordModerationActionPort {
    /** 같은 대상의 제한·해제를 트랜잭션 끝까지 줄 세운다("대상별 제한과 해제를 직렬화"). */
    suspend fun lockTarget(target: ReportTarget)

    /** 대상이 있고 삭제되지 않았으면 그 소유 프로필(`subject_profile_id`), 아니면 `null`. */
    suspend fun subjectProfileOf(target: ReportTarget): UUID?

    /** 대상에 지금 적용 중인 제한. 없으면 `null`. */
    suspend fun activeRestrictionOf(target: ReportTarget): UUID?

    /** 조치 한 건을 잠그고 읽는다. 없으면 `null`. */
    suspend fun findActionForUpdate(actionId: UUID): StoredModerationAction?

    /**
     * [reportIds] 중 보관 중인 신고. 신고 행을 공유 잠금해 같은 트랜잭션이 끝날 때까지 파기되지 않게 한다
     * ("증빙 파기와 조치의 근거 연결이 동시에 진행되면 보존 여부를 같은 트랜잭션에서 확인").
     */
    suspend fun retainedReports(
        reportIds: Set<UUID>,
        now: Instant,
    ): List<LinkableReport>

    suspend fun insertAction(action: NewModerationAction)

    /** 적용 중인 제한을 끝낸다. */
    suspend fun endRestriction(
        actionId: UUID,
        endedAt: Instant,
        retainUntil: Instant,
    )

    suspend fun linkReports(
        actionId: UUID,
        reportIds: Collection<UUID>,
    )
}

data class StoredModerationAction(
    val id: UUID,
    val target: ReportTarget,
    val actionType: ModerationActionType,
    val subjectProfileId: UUID,
    val endedAt: Instant?,
)

data class NewModerationAction(
    val id: UUID,
    val target: ReportTarget,
    val subjectProfileId: UUID,
    val actionType: ModerationActionType,
    val reason: String,
    val actorAdminId: UUID,
    val reversesActionId: UUID?,
    val createdAt: Instant,
    val retainUntil: Instant?,
) {
    override fun toString(): String = "NewModerationAction(id=$id, target=$target, actionType=$actionType, reason=<hidden>)"
}
