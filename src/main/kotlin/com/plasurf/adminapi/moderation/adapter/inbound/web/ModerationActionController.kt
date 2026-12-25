package com.plasurf.adminapi.moderation.adapter.inbound.web

import com.plasurf.adminapi.moderation.application.port.inbound.RecordModerationActionCommand
import com.plasurf.adminapi.moderation.application.port.inbound.RecordModerationActionUseCase
import com.plasurf.adminapi.moderation.domain.ModerationActionType
import com.plasurf.adminapi.moderation.domain.ModerationInvalidException
import com.plasurf.adminapi.moderation.domain.ReportTarget
import com.plasurf.adminapi.shared.auth.AuthenticatedAdmin
import com.plasurf.adminapi.shared.input.InputNormalization
import com.plasurf.adminapi.shared.input.web.RequestBodyErrors
import org.springframework.http.CacheControl
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.JsonNode
import java.util.UUID

/**
 * 노출 제한·해제 기록. 근거: plasurf-docs design/api/admin.md "노출 제한 또는 해제 기록", openapi/admin/moderation.yaml
 * `ModerationActionWrite`, `ModerationAction`
 *
 * 형식 오류가 하나라도 있으면 `400 VALIDATION_FAILED`(필드 오류 없음)만 보내고, 없으면 값 오류를 모아 `400 MODERATION_INVALID`와 필드
 * 오류로 보낸다. 판단 근거 길이·신고 연결·충돌은 유스케이스가 판정한다.
 * `Origin` 검사는 보안 체인이 한다.
 */
@RestController
class ModerationActionController(
    private val recordAction: RecordModerationActionUseCase,
) {
    @PostMapping("/moderation-actions")
    suspend fun record(
        @AuthenticationPrincipal admin: AuthenticatedAdmin,
        @RequestBody request: ModerationActionWriteRequest,
    ): ResponseEntity<ModerationActionResponse> {
        val errors = RequestBodyErrors(::ModerationInvalidException)
        val targetType =
            errors.string(request.targetType)?.let {
                ModerationApiValues.targetTypeOf(it) ?: errors.invalid(TARGET_TYPE, "UNSUPPORTED_VALUE")
            }
        val targetId = errors.uuid(request.targetId)
        val actionType =
            errors.string(request.actionType)?.let {
                ModerationApiValues.actionTypeOf(it) ?: errors.invalid(ACTION_TYPE, "UNSUPPORTED_VALUE")
            }
        // 저장할 수 없는 문자는 바꾸거나 지우지 않고 입력 오류다. reason에 정해진 필드 코드가 없어 기본값인 VALIDATION_FAILED를 쓴다
        // (docs/conventions.md "입력 검증").
        val reason = errors.string(request.reason)?.let { if (InputNormalization.hasUnstorableCharacter(it)) errors.malformed() else it }
        val reportIds = reportIdsOf(request.reportIds, errors)
        val reversesActionId = reversesActionIdOf(request.reversesActionId, actionType, errors)
        errors.throwIfAny()
        val command =
            RecordModerationActionCommand(
                actor = admin,
                target = ReportTarget(targetType!!, targetId!!),
                actionType = actionType!!,
                reason = reason!!,
                reportIds = reportIds,
                reversesActionId = reversesActionId,
            )
        val action = recordAction.record(command)
        return ResponseEntity
            .status(HttpStatus.CREATED)
            .cacheControl(CacheControl.noStore().cachePrivate())
            .body(ModerationActionResponse.from(action))
    }

    /** 선택 입력. 같은 UUID는 하나로 합친다. `null`이거나 배열이 아니거나 원소가 UUID 문자열이 아니면 형식 오류다. */
    private fun reportIdsOf(
        node: JsonNode?,
        errors: RequestBodyErrors,
    ): Set<UUID> {
        if (node == null) return emptySet()
        if (!node.isArray) return errors.malformed<Set<UUID>>().orEmpty()
        return (0 until node.size()).mapNotNull { index -> errors.uuid(node[index]) }.toSet()
    }

    /** 해제에는 필요하고 제한에서는 생략한다. `null`과 UUID 형식 오류는 조치 종류와 관계없이 형식 오류다. */
    private fun reversesActionIdOf(
        node: JsonNode?,
        actionType: ModerationActionType?,
        errors: RequestBodyErrors,
    ): UUID? {
        val id = if (node == null) null else errors.uuid(node) ?: return null
        return when (actionType) {
            ModerationActionType.RELEASE_VISIBILITY -> id ?: errors.invalid(REVERSES_ACTION_ID, "REQUIRED")
            ModerationActionType.RESTRICT_VISIBILITY -> if (id == null) null else errors.invalid(REVERSES_ACTION_ID, "NOT_ALLOWED")
            null -> null
        }
    }

    private companion object {
        const val TARGET_TYPE = "targetType"
        const val ACTION_TYPE = "actionType"
        const val REVERSES_ACTION_ID = "reversesActionId"
    }
}

/** OpenAPI: ModerationActionWrite. 필드를 JsonNode로 받아 형식 오류와 값 오류를 계약대로 나눈다. */
data class ModerationActionWriteRequest(
    val targetType: JsonNode?,
    val targetId: JsonNode?,
    val actionType: JsonNode?,
    val reason: JsonNode?,
    val reportIds: JsonNode?,
    val reversesActionId: JsonNode?,
) {
    override fun toString(): String = "ModerationActionWriteRequest(targetType=$targetType, actionType=$actionType, reason=<hidden>)"
}
