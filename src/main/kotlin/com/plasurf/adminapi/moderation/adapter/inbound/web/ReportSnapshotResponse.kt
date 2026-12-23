package com.plasurf.adminapi.moderation.adapter.inbound.web

import com.plasurf.adminapi.moderation.domain.ReportSnapshot
import com.plasurf.adminapi.moderation.domain.SnapshotContent
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

/**
 * OpenAPI: ReportSnapshot. 근거: plasurf-docs design/api/admin.md "신고 증빙 조회", "신고와 증빙 응답 형식"
 *
 * 선택 값이 없으면 생략하지 않고 `null`이다. 사진은 열람 경로만 보내고 객체 키·버전은 보내지 않는다.
 * 내용은 신고 증빙 원문이라 `toString`에서 뺀다.
 */
data class ReportSnapshotResponse(
    val id: UUID,
    val targetType: String,
    val targetId: UUID,
    val version: String,
    val capturedAt: Instant,
    val content: ContentView,
    val photos: List<PhotoView>,
) {
    override fun toString(): String = "ReportSnapshotResponse(id=$id, targetType=$targetType, targetId=$targetId, content=<hidden>)"

    sealed interface ContentView

    data class ProfileContentView(
        val username: String,
        val nickname: String?,
        val bio: String?,
    ) : ContentView

    data class PostContentView(
        val placeId: UUID,
        val text: String?,
    ) : ContentView

    data class ReviewContentView(
        val placeId: UUID,
        val rating: BigDecimal?,
        val text: String?,
    ) : ContentView

    /**
     * CONTRACT-GAP(#69): 관리자 증빙 사진의 `accessPath` 기준 주소가 계약에 없어, 임시로 회원 API의 `MediaRef.accessPath`처럼 API 기본
     * 주소(`/api/v1`) 뒤에 붙는 경로로 둔다. 근거: plasurf-docs design/api/places-and-records.md "파일 전송과 열람 순서"
     */
    data class PhotoView(
        val id: UUID,
        val accessPath: String,
    )

    companion object {
        fun from(snapshot: ReportSnapshot) =
            ReportSnapshotResponse(
                id = snapshot.id,
                targetType = ModerationApiValues.targetType(snapshot.target.type),
                targetId = snapshot.target.id,
                version = snapshot.version.toString(),
                capturedAt = snapshot.capturedAt,
                content =
                    when (val content = snapshot.content) {
                        is SnapshotContent.Profile -> ProfileContentView(content.username, content.nickname, content.bio)
                        is SnapshotContent.Post -> PostContentView(content.placeId, content.text)
                        is SnapshotContent.RepresentativeReview -> ReviewContentView(content.placeId, content.rating, content.text)
                    },
                photos = snapshot.photos.map { PhotoView(it.id, "/report-snapshots/${snapshot.id}/photos/${it.id}") },
            )
    }
}
