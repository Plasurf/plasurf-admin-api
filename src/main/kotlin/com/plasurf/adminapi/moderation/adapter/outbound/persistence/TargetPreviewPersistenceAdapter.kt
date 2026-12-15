package com.plasurf.adminapi.moderation.adapter.outbound.persistence

import com.plasurf.adminapi.moderation.application.port.outbound.LoadTargetPreviewsPort
import com.plasurf.adminapi.moderation.domain.PlaceRef
import com.plasurf.adminapi.moderation.domain.ReportTarget
import com.plasurf.adminapi.moderation.domain.ReportTargetType
import com.plasurf.adminapi.moderation.domain.TargetPreview
import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.r2dbc.select
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.util.UUID

/**
 * 신고 대상 미리보기. 현재 프로필·게시글·대표 리뷰와 장소 이름을 종류별 ID 묶음으로 한 번씩 읽는다(N+1 없음).
 * 근거: plasurf-docs design/api/admin.md "신고 대상 미리보기", design/data-model.md `moderation_actions` "대상 미리보기"
 *
 * - 원본이 없으면(게시글 행 삭제, 대표 리뷰 삭제로 `review_id`가 비워짐, 삭제된 프로필) 미리보기를 만들지 않는다.
 * - 활성 제한은 현재 정보 조회를 막지 않는다. 노출 제한 여부와 관계없이 읽는다.
 */
@Component
class TargetPreviewPersistenceAdapter : LoadTargetPreviewsPort {
    override suspend fun previewsOf(targets: Collection<ReportTarget>): Map<ReportTarget, TargetPreview> {
        val idsByType = targets.groupBy({ it.type }, { it.id })
        val profiles = profilesOf(idsByType[ReportTargetType.PROFILE].orEmpty())
        val posts = postPlacesOf(idsByType[ReportTargetType.POST].orEmpty())
        val reviews = reviewsOf(idsByType[ReportTargetType.REPRESENTATIVE_REVIEW].orEmpty())
        val places = placeNamesOf((posts.values + reviews.values.map { it.first }).toSet())
        val result = mutableMapOf<ReportTarget, TargetPreview>()
        profiles.forEach { (id, preview) -> result[ReportTarget(ReportTargetType.PROFILE, id)] = preview }
        posts.forEach { (id, placeId) ->
            places[placeId]?.let { result[ReportTarget(ReportTargetType.POST, id)] = TargetPreview.Post(PlaceRef(placeId, it)) }
        }
        reviews.forEach { (id, review) ->
            val (placeId, rating) = review
            places[placeId]?.let {
                result[ReportTarget(ReportTargetType.REPRESENTATIVE_REVIEW, id)] = TargetPreview.Review(PlaceRef(placeId, it), rating)
            }
        }
        return result
    }

    // 삭제한 프로필은 사용자명이 비워진다(plasurf-infra V8 profiles CHECK). 활성 프로필만 미리보기를 만든다.
    private suspend fun profilesOf(ids: List<UUID>): Map<UUID, TargetPreview.Profile> {
        if (ids.isEmpty()) return emptyMap()
        return PreviewProfilesTable
            .select(PreviewProfilesTable.id, PreviewProfilesTable.username, PreviewProfilesTable.nickname)
            .where {
                (PreviewProfilesTable.id inList ids) and
                    (PreviewProfilesTable.status eq ACTIVE) and
                    PreviewProfilesTable.username.isNotNull()
            }.toList()
            .associate {
                it[PreviewProfilesTable.id] to TargetPreview.Profile(it[PreviewProfilesTable.username]!!, it[PreviewProfilesTable.nickname])
            }
    }

    private suspend fun postPlacesOf(ids: List<UUID>): Map<UUID, UUID> {
        if (ids.isEmpty()) return emptyMap()
        return PreviewPostsTable
            .select(PreviewPostsTable.id, PreviewPostsTable.placeId)
            .where { PreviewPostsTable.id inList ids }
            .toList()
            .associate { it[PreviewPostsTable.id] to it[PreviewPostsTable.placeId] }
    }

    private suspend fun reviewsOf(ids: List<UUID>): Map<UUID, Pair<UUID, BigDecimal?>> {
        if (ids.isEmpty()) return emptyMap()
        return PreviewReviewsTable
            .select(PreviewReviewsTable.reviewId, PreviewReviewsTable.placeId, PreviewReviewsTable.rating)
            .where { PreviewReviewsTable.reviewId inList ids }
            .toList()
            .associate { it[PreviewReviewsTable.reviewId]!! to (it[PreviewReviewsTable.placeId] to it[PreviewReviewsTable.rating]) }
    }

    private suspend fun placeNamesOf(ids: Set<UUID>): Map<UUID, String> {
        if (ids.isEmpty()) return emptyMap()
        return PreviewPlacesTable
            .select(PreviewPlacesTable.id, PreviewPlacesTable.name)
            .where { PreviewPlacesTable.id inList ids }
            .toList()
            .associate { it[PreviewPlacesTable.id] to it[PreviewPlacesTable.name] }
    }

    private companion object {
        const val ACTIVE = "ACTIVE"
    }
}
