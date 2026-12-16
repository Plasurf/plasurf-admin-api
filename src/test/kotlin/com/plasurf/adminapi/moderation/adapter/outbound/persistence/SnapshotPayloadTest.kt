package com.plasurf.adminapi.moderation.adapter.outbound.persistence

import com.plasurf.adminapi.moderation.domain.ReportTargetType
import com.plasurf.adminapi.moderation.domain.SnapshotContent
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import java.util.UUID

// CONTRACT-GAP(#69) 제안 형식 schemaVersion 1의 해석. OpenAPI ReportSnapshot의 rating(1~5, 0.5 단위)
class SnapshotPayloadTest {
    private val mapper = JsonMapper.builder().build()
    private val snapshotId = UUID.randomUUID()
    private val placeId = UUID.randomUUID()

    private fun review(rating: String) =
        SnapshotPayload.read(
            snapshotId,
            ReportTargetType.REPRESENTATIVE_REVIEW,
            mapper.readTree("""{"schemaVersion":1,"content":{"placeId":"$placeId","rating":$rating,"text":"원문"},"photos":[]}"""),
        )

    private fun ratingOf(rating: String) = (review(rating).first as SnapshotContent.RepresentativeReview).rating

    @Test
    @DisplayName("별점은 1~5의 0.5 단위 숫자나 null만 받는다")
    fun validatesRating() {
        assertThat(ratingOf("1")).isEqualByComparingTo("1")
        assertThat(ratingOf("4.5")).isEqualByComparingTo("4.5")
        assertThat(ratingOf("5.0")).isEqualByComparingTo("5")
        assertThat(ratingOf("null")).isNull()
        listOf("0.5", "5.5", "4.25", "\"4.5\"").forEach { rating ->
            assertThatThrownBy { review(rating) }.isInstanceOf(IllegalStateException::class.java).hasMessageContaining("rating")
        }
    }

    @Test
    @DisplayName("선택 값도 키가 있어야 하고, 사진은 순서대로 id·객체 키·버전을 읽는다")
    fun readsPhotosAndRequiresKeys() {
        val first = UUID.randomUUID()
        val second = UUID.randomUUID()
        val (_, photos) =
            SnapshotPayload.read(
                snapshotId,
                ReportTargetType.POST,
                mapper.readTree(
                    """{"schemaVersion":1,"content":{"placeId":"$placeId","text":null},"photos":[""" +
                        """{"id":"$first","objectKey":"evidence/a","objectVersion":null},""" +
                        """{"id":"$second","objectKey":"evidence/b","objectVersion":"3"}]}""",
                ),
            )
        assertThat(photos.map { it.id }).containsExactly(first, second)
        assertThat(photos.map { it.objectKey }).containsExactly("evidence/a", "evidence/b")
        assertThat(photos.map { it.objectVersion }).containsExactly(null, "3")

        assertThatThrownBy {
            SnapshotPayload.read(
                snapshotId,
                ReportTargetType.POST,
                mapper.readTree("""{"schemaVersion":1,"content":{"placeId":"$placeId"},"photos":[]}"""),
            )
        }.hasMessageContaining("text")
    }

    @Test
    @DisplayName("오류 메시지에는 증빙 ID와 필드 이름만 있고 증빙 원문 값은 없다")
    fun errorMessagesHideValues() {
        assertThatThrownBy {
            SnapshotPayload.read(
                snapshotId,
                ReportTargetType.PROFILE,
                mapper.readTree("""{"schemaVersion":1,"content":{"username":12345,"nickname":"비밀닉네임","bio":null},"photos":[]}"""),
            )
        }.hasMessageContaining(snapshotId.toString())
            .hasMessageContaining("username")
            .hasMessageNotContaining("비밀닉네임")
            .hasMessageNotContaining("12345")
    }
}
