package com.plasurf.adminapi.moderation.adapter.outbound.persistence

import com.plasurf.adminapi.moderation.adapter.outbound.persistence.ModerationSql.query
import com.plasurf.adminapi.moderation.adapter.outbound.persistence.ModerationSql.uuid
import com.plasurf.adminapi.moderation.application.port.outbound.LoadReportSnapshotsPort
import com.plasurf.adminapi.moderation.domain.ReportSnapshot
import com.plasurf.adminapi.moderation.domain.ReportTarget
import com.plasurf.adminapi.moderation.domain.ReportTargetType
import com.plasurf.adminapi.moderation.domain.SnapshotContent
import com.plasurf.adminapi.moderation.domain.SnapshotPhoto
import com.plasurf.adminapi.shared.input.canonicalUuidOf
import org.springframework.stereotype.Component
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

/**
 * 신고 증빙 읽기. 호출하는 유스케이스가 연 트랜잭션 안에서 돈다.
 * 근거: plasurf-docs design/data-model.md `report_snapshots`, design/api/admin.md "신고 증빙 조회", "신고와 조치의 보관 기한"
 *
 * 보관 중인 신고가 하나도 참조하지 않는 증빙은 없는 것으로 본다(`404`).
 */
@Component
class ReportSnapshotPersistenceAdapter : LoadReportSnapshotsPort {
    // 앱 매퍼의 입력 설정(문자열 강제 등)과 상관없이 트리로만 읽는다.
    private val mapper = JsonMapper.builder().build()

    override suspend fun findSnapshot(
        snapshotId: UUID,
        now: Instant,
    ): ReportSnapshot? {
        // retainedReports 안에서 report_snapshots를 `s`로 쓰므로 바깥 증빙은 `rs`로 부른다.
        val retained = ModerationSql.retainedReports(now, listOf(SqlPart("r.snapshot_id = rs.id", emptyList())))
        val sql =
            """
            SELECT rs.id, rs.target_type, rs.target_id, rs.target_version, rs.payload::text AS payload, rs.created_at
            FROM report_snapshots rs
            WHERE rs.id = ? AND EXISTS (${retained.sql})
            """.trimIndent()
        return query(SqlPart(sql, listOf(uuid(snapshotId)) + retained.args)) { row ->
            val id = row.uuid("id")
            val type = ReportTargetType.valueOf(row.get("target_type", String::class.java)!!)
            val payload = row.get("payload", String::class.java)!!
            val (content, photos) = SnapshotPayload.read(id, type, mapper.readTree(payload))
            ReportSnapshot(
                id = id,
                target = ReportTarget(type, row.uuid("target_id")),
                version = row.long("target_version"),
                capturedAt = row.instant("created_at")!!,
                content = content,
                photos = photos,
            )
        }.singleOrNull()
    }
}

/**
 * `report_snapshots.payload` schemaVersion 1 해석. 근거: plasurf-docs design/data-model.md "증빙 payload v1"
 *
 * 회원 API가 쓰는 값이라 형식이 맞지 않으면 계약에 없는 값을 응답에 넣지 않으려고 서버 오류로 끝낸다.
 * 오류 메시지에는 증빙 ID와 필드 이름만 넣고 값(신고 증빙 원문)은 넣지 않는다.
 */
internal object SnapshotPayload {
    private const val SCHEMA_VERSION = 1

    fun read(
        snapshotId: UUID,
        type: ReportTargetType,
        payload: JsonNode,
    ): Pair<SnapshotContent, List<SnapshotPhoto>> {
        val fields = Fields(snapshotId, payload)
        check(payload.isObject && fields.int("schemaVersion") == SCHEMA_VERSION) {
            "증빙 $snapshotId 의 payload를 해석할 수 없음: 알 수 없는 schemaVersion"
        }
        val content = fields.child("content")
        val photos = fields.array("photos").map { fields.at(it).photo() }
        // 프로필에는 당시 프로필 사진을 최대 한 장 담는다.
        fields.expect(type != ReportTargetType.PROFILE || photos.size <= 1, "photos")
        return contentOf(type, content) to photos
    }

    private fun contentOf(
        type: ReportTargetType,
        content: Fields,
    ): SnapshotContent =
        when (type) {
            ReportTargetType.PROFILE -> {
                SnapshotContent.Profile(content.text("username"), content.textOrNull("nickname"), content.textOrNull("bio"))
            }

            ReportTargetType.POST -> {
                SnapshotContent.Post(content.uuid("placeId"), content.textOrNull("text"))
            }

            ReportTargetType.REPRESENTATIVE_REVIEW -> {
                SnapshotContent.RepresentativeReview(content.uuid("placeId"), content.rating("rating"), content.textOrNull("text"))
            }
        }

    private fun Fields.photo() =
        SnapshotPhoto(
            uuid("id"),
            text("objectKey").also {
                expect(it.isNotBlank(), "objectKey")
            },
            textOrNull("objectVersion"),
        )

    private class Fields(
        val snapshotId: UUID,
        val node: JsonNode,
    ) {
        fun at(child: JsonNode) = Fields(snapshotId, child)

        fun child(name: String): Fields = Fields(snapshotId, field(name).also { expect(it.isObject, name) })

        fun array(name: String): List<JsonNode> {
            val array = field(name)
            expect(array.isArray, name)
            return (0 until array.size()).map { array[it] }
        }

        fun int(name: String): Int? = node.get(name)?.takeIf { it.isIntegralNumber }?.intValue()

        fun text(name: String): String = field(name).also { expect(it.isString, name) }.stringValue()!!

        fun textOrNull(name: String): String? = field(name).takeUnless { it.isNull }?.let { text(name) }

        fun uuid(name: String): UUID {
            val parsed = canonicalUuidOf(text(name))
            expect(parsed != null, name)
            return parsed!!
        }

        // OpenAPI ReportSnapshot: 1~5, 0.5 단위 숫자 또는 null
        fun rating(name: String): BigDecimal? {
            val value = field(name)
            if (value.isNull) return null
            expect(value.isNumber, name)
            val rating = value.decimalValue()
            val valid =
                rating >= BigDecimal.ONE && rating <= BigDecimal(5) && rating.multiply(BigDecimal(2)).stripTrailingZeros().scale() <= 0
            expect(valid, name)
            return rating
        }

        // 필드가 없으면 형식 오류다. 선택 값도 키는 있고 값이 null이어야 한다.
        private fun field(name: String): JsonNode = node.get(name) ?: fail(name)

        fun expect(
            valid: Boolean,
            name: String,
        ) {
            if (!valid) fail(name)
        }

        private fun fail(name: String): Nothing = throw IllegalStateException("증빙 $snapshotId 의 payload를 해석할 수 없음: $name")
    }
}
