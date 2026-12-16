package com.plasurf.adminapi.moderation.application.port.inbound

import com.plasurf.adminapi.moderation.domain.ModerationAction
import com.plasurf.adminapi.moderation.domain.ModerationActionType
import com.plasurf.adminapi.moderation.domain.ReportTarget
import com.plasurf.adminapi.shared.auth.AuthenticatedAdmin
import java.util.UUID

/** `POST /moderation-actions`. 노출 제한을 걸거나 기존 제한을 해제하고, 생성한 조치를 이력 조회와 같은 모양으로 돌려준다. */
interface RecordModerationActionUseCase {
    suspend fun record(command: RecordModerationActionCommand): ModerationAction
}

/**
 * @property reason 받은 그대로의 판단 근거. 정규화와 길이 검사는 유스케이스가 한다
 * @property reversesActionId 해제할 원래 제한. 해제에만 있다(입력 검사는 inbound web 어댑터)
 */
data class RecordModerationActionCommand(
    val actor: AuthenticatedAdmin,
    val target: ReportTarget,
    val actionType: ModerationActionType,
    val reason: String,
    val reportIds: Set<UUID>,
    val reversesActionId: UUID?,
) {
    // 판단 근거는 관리자가 쓴 원문이라 로그·예외 메시지에 남기지 않는다.
    override fun toString(): String =
        "RecordModerationActionCommand(actor=${actor.adminId}, target=$target, actionType=$actionType, reason=<hidden>, " +
            "reportIds=$reportIds, reversesActionId=$reversesActionId)"
}
