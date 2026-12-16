package com.plasurf.adminapi.moderation.adapter.inbound.web

import com.plasurf.adminapi.moderation.application.port.inbound.RecordModerationActionCommand
import com.plasurf.adminapi.moderation.application.port.inbound.RecordModerationActionUseCase
import com.plasurf.adminapi.moderation.domain.ModerationActionType
import com.plasurf.adminapi.moderation.domain.ReportTarget
import com.plasurf.adminapi.shared.auth.AuthenticatedAdmin
import com.plasurf.adminapi.shared.error.DomainException
import com.plasurf.adminapi.shared.error.ErrorKind
import com.plasurf.adminapi.shared.error.FieldError
import com.plasurf.adminapi.shared.input.InputNormalization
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
 * 형식 오류는 모두 모아 `400 VALIDATION_FAILED`와 필드 오류로 보낸다. 판단 근거 길이·신고 연결·충돌은 유스케이스가 판정한다.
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
        val errors = mutableListOf<FieldError>()
        val targetType =
            request.targetType.string(TARGET_TYPE, errors)?.let {
                ModerationApiValues.targetTypeOf(it)
                    ?: errors.format(TARGET_TYPE)
            }
        val targetId = request.targetId.uuid(TARGET_ID, errors)
        val actionType =
            request.actionType.string(ACTION_TYPE, errors)?.let {
                ModerationApiValues.actionTypeOf(it)
                    ?: errors.format(ACTION_TYPE)
            }
        // 저장할 수 없는 문자는 바꾸거나 지우지 않고 입력 오류다 (docs/conventions.md "입력 검증").
        val rawReason = request.reason.string(REASON, errors)
        val reason = rawReason?.takeUnless(InputNormalization::hasUnstorableCharacter) ?: rawReason?.let { errors.format<String>(REASON) }
        val reportIds = reportIdsOf(request.reportIds, errors)
        val reversesActionId = reversesActionIdOf(request.reversesActionId, actionType, errors)
        if (errors.isNotEmpty()) throw DomainException(ErrorKind.INVALID, "VALIDATION_FAILED", "입력값을 확인해 주세요.", fieldErrors = errors)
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

    // CONTRACT-GAP(#66): 필드 오류 코드가 계약에 없어 없거나 null이면 REQUIRED, 타입·형식·enum이 틀리면 FORMAT으로 둔다.
    private fun JsonNode?.string(
        field: String,
        errors: MutableList<FieldError>,
    ): String? {
        if (this == null || isNull) return errors.required(field)
        return if (isString) stringValue() else errors.format(field)
    }

    private fun JsonNode?.uuid(
        field: String,
        errors: MutableList<FieldError>,
    ): UUID? = string(field, errors)?.let { uuidOf(it) ?: errors.format(field) }

    // CONTRACT-GAP(#66): reportIds 중복은 하나로 합친다. 배열이 아니거나 원소가 UUID 문자열이 아니면 FORMAT이다.
    private fun reportIdsOf(
        node: JsonNode?,
        errors: MutableList<FieldError>,
    ): Set<UUID> {
        if (node == null) return emptySet()
        if (!node.isArray) return errors.format<Set<UUID>>(REPORT_IDS).let { emptySet() }
        val ids = (0 until node.size()).map { index -> node[index].takeIf { it.isString }?.stringValue()?.let(::uuidOf) }
        if (ids.any { it == null }) errors.format<Unit>(REPORT_IDS)
        return ids.filterNotNull().toSet()
    }

    // 해제에는 원래 제한 ID가 필요하다(OpenAPI if/then). CONTRACT-GAP(#66): 제한 요청에 보내면 조용히 버리지 않고 FORMAT이다.
    private fun reversesActionIdOf(
        node: JsonNode?,
        actionType: ModerationActionType?,
        errors: MutableList<FieldError>,
    ): UUID? =
        when (actionType) {
            ModerationActionType.RELEASE_VISIBILITY -> node.uuid(REVERSES_ACTION_ID, errors)
            ModerationActionType.RESTRICT_VISIBILITY -> if (node == null) null else errors.format(REVERSES_ACTION_ID)
            null -> null
        }

    // OpenAPI `format: uuid`: 8-4-4-4-12 표준형만 받고 대소문자는 가리지 않는다(경로·쿼리의 UUID 변환과 같게).
    // `UUID.fromString`은 `1-1-1-1-1` 같은 줄임 형식도 받으므로 표준형과 다시 비교한다.
    private fun uuidOf(value: String): UUID? =
        try {
            UUID.fromString(value).takeIf { it.toString().equals(value, ignoreCase = true) }
        } catch (_: IllegalArgumentException) {
            null
        }

    private fun <T> MutableList<FieldError>.required(field: String): T? {
        add(FieldError(field, "REQUIRED"))
        return null
    }

    private fun <T> MutableList<FieldError>.format(field: String): T? {
        add(FieldError(field, "FORMAT"))
        return null
    }

    private companion object {
        const val TARGET_TYPE = "targetType"
        const val TARGET_ID = "targetId"
        const val ACTION_TYPE = "actionType"
        const val REASON = "reason"
        const val REPORT_IDS = "reportIds"
        const val REVERSES_ACTION_ID = "reversesActionId"
    }
}

/** OpenAPI: ModerationActionWrite. 필드를 JsonNode로 받아 필드별 형식 오류를 계약대로 나눈다. */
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
