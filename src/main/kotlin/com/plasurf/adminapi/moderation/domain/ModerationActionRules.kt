package com.plasurf.adminapi.moderation.domain

import com.plasurf.adminapi.shared.error.DomainException
import com.plasurf.adminapi.shared.error.ErrorKind
import com.plasurf.adminapi.shared.error.FieldError
import com.plasurf.adminapi.shared.input.InputNormalization
import java.time.Duration
import java.util.UUID

/**
 * 근거로 연결하려는 보관 중인 신고. 소유 프로필은 신고 시점 값이다.
 * 근거: plasurf-docs design/data-model.md `moderation_action_reports`("신고 시점의 소유 프로필 ID를 사용한다")
 */
data class LinkableReport(
    val id: UUID,
    val target: ReportTarget,
    val ownerProfileIdAtReport: UUID,
)

/**
 * 노출 제한·해제 규칙. 근거: plasurf-docs design/api/admin.md "노출 제한 또는 해제 기록",
 * policies/product-policy.md "관리자 조치와 근거", design/data-model.md `moderation_actions`
 */
object ModerationActionRules {
    const val MAX_REASON_LENGTH = 1_000

    /** 제한이 끝난 뒤 조치 기록을 보관하는 기간. 해제 행은 원래 제한과 같은 기한이다. */
    val RETENTION_AFTER_END: Duration = Duration.ofDays(90)

    /**
     * 판단 근거: 앞뒤 공백을 지우고 NFC로 정규화한 값이 1~1,000 코드 포인트여야 한다. 정규화한 값을 저장한다.
     * 정규화와 길이 계산은 `InputNormalization`으로만 한다 (REVIEW.md R-10).
     */
    fun reasonOf(raw: String): String {
        val reason = InputNormalization.text(raw)
        val length = InputNormalization.codePointLength(reason)
        if (length == 0) throw ModerationInvalidException(FieldError("reason", "REQUIRED"))
        if (length > MAX_REASON_LENGTH) throw ModerationInvalidException(FieldError("reason", "TOO_LONG"))
        return reason
    }

    /**
     * [report]를 [target] 조치의 근거로 연결할 수 있는지. 게시글·대표 리뷰 조치에는 같은 종류·ID의 신고, 프로필 조치에는 그
     * 프로필 자체의 신고와 신고 당시 그 프로필이 작성한 게시글·대표 리뷰의 신고를 연결할 수 있다.
     */
    fun linkable(
        target: ReportTarget,
        report: LinkableReport,
    ): Boolean =
        when (target.type) {
            ReportTargetType.PROFILE -> {
                report.target == target ||
                    (report.target.type != ReportTargetType.PROFILE && report.ownerProfileIdAtReport == target.id)
            }

            ReportTargetType.POST, ReportTargetType.REPRESENTATIVE_REVIEW -> {
                report.target == target
            }
        }
}

/** `400 MODERATION_INVALID`와 필드 오류. 근거: plasurf-docs design/api/admin.md "노출 제한 또는 해제 기록" 실패 표 */
class ModerationInvalidException(
    fieldErrors: List<FieldError>,
) : DomainException(
        kind = ErrorKind.INVALID,
        code = "MODERATION_INVALID",
        clientMessage = "조치 내용을 확인해 주세요.",
        fieldErrors = fieldErrors,
    ) {
    constructor(fieldError: FieldError) : this(listOf(fieldError))
}

/**
 * 이미 제한 중이거나, 현재 존재하지 않는 대상(삭제됐거나 생성된 적 없음)을 제한하려 하거나, 이미 끝난 제한을 해제하려 함: `409 MODERATION_CONFLICT`.
 * 웹은 최신 조치 상태를 다시 불러온다.
 */
class ModerationConflictException :
    DomainException(
        kind = ErrorKind.CONFLICT,
        code = "MODERATION_CONFLICT",
        clientMessage = "대상의 조치 상태가 바뀌었습니다. 최신 상태를 확인해 주세요.",
    )
