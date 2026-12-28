package com.plasurf.adminapi.moderation.domain

import com.plasurf.adminapi.shared.error.DomainException
import com.plasurf.adminapi.shared.error.ErrorKind
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

/**
 * 신고 당시 고정한 대상 내용과 증빙 사진. 근거: plasurf-docs design/data-model.md `report_snapshots`,
 * design/api/admin.md "신고 증빙 조회"
 *
 * 내용은 신고 증빙 원문이라 로그·오류·감사 이벤트에 남기지 않는다(`toString`에서 뺀다).
 *
 * @property version 신고 당시 대상의 콘텐츠 버전
 * @property capturedAt 증빙을 저장한 시각
 * @property photos 신고 당시 표시 순서
 */
data class ReportSnapshot(
    val id: UUID,
    val target: ReportTarget,
    val version: Long,
    val capturedAt: Instant,
    val content: SnapshotContent,
    val photos: List<SnapshotPhoto>,
) {
    override fun toString(): String = "ReportSnapshot(id=$id, target=$target, version=$version, content=<hidden>, photos=${photos.size})"
}

/** 유형별 증빙 내용. 신고 당시 값이 없던 선택 항목은 `null`이다. */
sealed interface SnapshotContent {
    data class Profile(
        val username: String,
        val nickname: String?,
        val bio: String?,
    ) : SnapshotContent

    data class Post(
        val placeId: UUID,
        val text: String?,
    ) : SnapshotContent

    /** @property rating 1~5, 0.5 단위 */
    data class RepresentativeReview(
        val placeId: UUID,
        val rating: BigDecimal?,
        val text: String?,
    ) : SnapshotContent
}

/**
 * 증빙 사진 사본. 객체 키·버전은 서명 URL을 만들 때만 쓰고 화면에 보내지 않는다
 * (plasurf-docs design/api/admin.md "신고와 증빙 응답 형식": 이미지 저장소 내부 경로를 화면으로 보내지 않는다).
 */
data class SnapshotPhoto(
    val id: UUID,
    val objectKey: String,
    val objectVersion: String?,
) {
    override fun toString(): String = "SnapshotPhoto(id=$id)"
}

/**
 * 보관 중인 신고가 참조하는 증빙이 없거나 그 증빙에 없는 사진이다: `404 NOT_FOUND`.
 * 근거: plasurf-docs design/api/admin.md "신고 증빙 조회", "신고 증빙 사진 열람"
 */
class ReportSnapshotNotFoundException :
    DomainException(
        kind = ErrorKind.NOT_FOUND,
        code = "NOT_FOUND",
        // shared/error/web의 CommonError.NOT_FOUND와 같은 문구다.
        clientMessage = "요청한 대상을 찾을 수 없습니다.",
    )
