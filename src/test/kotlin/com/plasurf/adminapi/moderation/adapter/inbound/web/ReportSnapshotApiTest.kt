package com.plasurf.adminapi.moderation.adapter.inbound.web

import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.support.AdminFixtures
import com.plasurf.adminapi.support.ModerationFixtures
import com.plasurf.adminapi.support.ModerationFixtures.Member
import com.plasurf.adminapi.support.PostgresTestDatabase
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.http.HttpHeaders
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.reactive.server.WebTestClient
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

// 신고 증빙 조회를 실제 PostgreSQL(plasurf-infra 마이그레이션 적용)로 확인한다.
// plasurf-docs design/api/admin.md "신고 증빙 조회", "신고와 증빙 응답 형식", "신고와 조치의 보관 기한",
// design/data-model.md report_snapshots, CONTRACT-GAP(#69)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ReportSnapshotApiTest {
    @LocalServerPort
    private var port: Int = 0

    @Autowired
    private lateinit var database: R2dbcDatabase

    @Autowired
    private lateinit var jsonMapper: JsonMapper

    private val admins by lazy { AdminFixtures(database) }
    private val content by lazy { ModerationFixtures(database) }

    private val operator by lazy { runBlocking { admins.createAdmin(activeRoles = setOf(AdminRole.SUPERADMIN)) } }
    private val operatorToken by lazy { sessionOf(operator.id) }

    private fun sessionOf(adminId: UUID): String {
        val now = Instant.now().truncatedTo(ChronoUnit.MICROS)
        return runBlocking { admins.createSession(adminId, now, now.plus(Duration.ofMinutes(30)), now.plus(Duration.ofHours(8))).token }
    }

    private fun get(
        snapshotId: UUID,
        token: String = operatorToken,
    ) = WebTestClient
        .bindToServer()
        .baseUrl("http://localhost:$port")
        .build()
        .get()
        .uri("/api/v1/report-snapshots/$snapshotId")
        .cookie("plasurf_admin_session", token)
        .exchange()

    private fun body(
        snapshotId: UUID,
        status: Int,
        token: String = operatorToken,
    ): Pair<JsonNode, String> {
        val raw =
            String(
                get(snapshotId, token)
                    .expectStatus()
                    .isEqualTo(status)
                    .expectBody()
                    .returnResult()
                    .responseBodyContent!!,
            )
        return jsonMapper.readTree(raw) to raw
    }

    private fun snapshot(snapshotId: UUID): JsonNode {
        val result =
            get(snapshotId)
                .expectStatus()
                .isOk
                .expectHeader()
                .valueEquals(HttpHeaders.CACHE_CONTROL, "no-store, private")
                .expectBody()
                .returnResult()
        return jsonMapper.readTree(result.responseBodyContent!!)
    }

    private val owner by lazy { runBlocking { content.createMember() } }
    private val reporter by lazy { runBlocking { content.createMember() } }

    private fun report(
        type: String,
        targetId: UUID,
        payload: String,
        createdAt: Instant = Instant.now().minus(Duration.ofDays(1)),
        by: Member = reporter,
    ) = runBlocking { content.report(type, targetId, owner, by, createdAt, snapshotPayload = payload) }

    private fun photos(vararg ids: UUID) =
        ids.joinToString(",", "[", "]") { """{"id":"$it","objectKey":"evidence/secret-key-$it","objectVersion":"17"}""" }

    @Test
    @DisplayName("게시글 증빙은 신고 당시 본문·장소와 순서대로 사진 열람 경로를 돌려주고, 객체 키는 응답에 없으며 원본이 삭제돼도 그대로다")
    fun returnsPostSnapshot() {
        val placeId = runBlocking { content.createPlace() }
        val post = runBlocking { content.createPost(owner, placeId) }
        val first = UUID.randomUUID()
        val second = UUID.randomUUID()
        val stored =
            report(
                "POST",
                post,
                """{"schemaVersion":1,"content":{"placeId":"$placeId","text":"신고 당시 본문"},"photos":${photos(first, second)}}""",
            )
        runBlocking { content.deletePost(post) }

        val (body, raw) = body(stored.snapshotId, 200)

        assertThat(body["id"].asString()).isEqualTo(stored.snapshotId.toString())
        assertThat(body["targetType"].asString()).isEqualTo("post")
        assertThat(body["targetId"].asString()).isEqualTo(post.toString())
        assertThat(body["version"].isString).isTrue()
        assertThat(body["version"].asString()).isEqualTo("1")
        assertThat(body["capturedAt"].asString()).isNotBlank()
        assertThat(body["content"]["placeId"].asString()).isEqualTo(placeId.toString())
        assertThat(body["content"]["text"].asString()).isEqualTo("신고 당시 본문")
        val photoList = body["photos"]
        assertThat((0 until photoList.size()).map { photoList[it]["id"].asString() }).containsExactly(first.toString(), second.toString())
        assertThat(photoList[0]["accessPath"].asString()).isEqualTo("/report-snapshots/${stored.snapshotId}/photos/$first")
        assertThat(photoList[0].propertyNames()).containsExactlyInAnyOrder("id", "accessPath")
        assertThat(raw).doesNotContain("secret-key").doesNotContain("objectVersion")
        assertThat(snapshot(stored.snapshotId)).isEqualTo(body)
    }

    @Test
    @DisplayName("프로필 증빙은 사용자명과 함께 없던 닉네임·소개를 생략하지 않고 null로, 사진이 없으면 빈 배열로 돌려준다")
    fun returnsProfileSnapshotWithNulls() {
        val stored =
            report(
                "PROFILE",
                owner.profileId,
                """{"schemaVersion":1,"content":{"username":"reported_user","nickname":null,"bio":null},"photos":[]}""",
            )

        val body = snapshot(stored.snapshotId)

        assertThat(body["targetType"].asString()).isEqualTo("profile")
        assertThat(body["content"]["username"].asString()).isEqualTo("reported_user")
        assertThat(body["content"].has("nickname")).isTrue()
        assertThat(body["content"]["nickname"].isNull).isTrue()
        assertThat(body["content"]["bio"].isNull).isTrue()
        assertThat(body["photos"].isArray).isTrue()
        assertThat(body["photos"].size()).isZero()
    }

    @Test
    @DisplayName("대표 리뷰 증빙은 별점을 숫자로, 본문이 없으면 null로 돌려준다")
    fun returnsReviewSnapshot() {
        val placeId = runBlocking { content.createPlace() }
        val review = runBlocking { content.createReview(owner, placeId, null) }
        val stored =
            report(
                "REPRESENTATIVE_REVIEW",
                review,
                """{"schemaVersion":1,"content":{"placeId":"$placeId","rating":4.5,"text":null},"photos":[]}""",
            )

        val body = snapshot(stored.snapshotId)

        assertThat(body["targetType"].asString()).isEqualTo("review")
        assertThat(body["content"]["rating"].isNumber).isTrue()
        assertThat(body["content"]["rating"].decimalValue()).isEqualByComparingTo("4.5")
        assertThat(body["content"]["text"].isNull).isTrue()
    }

    @Test
    @DisplayName("보관이 끝난 신고만 참조하는 증빙과 없는 증빙은 404이고, 기한이 지났어도 적용 중인 제한의 근거면 조회한다")
    fun hidesUnretainedSnapshots() {
        val placeId = runBlocking { content.createPlace() }
        val payload = """{"schemaVersion":1,"content":{"placeId":"$placeId","text":"본문"},"photos":[]}"""
        val expiredPost = runBlocking { content.createPost(owner, placeId) }
        val expired = report("POST", expiredPost, payload, createdAt = Instant.now().minus(Duration.ofDays(100)))
        val pinnedPost = runBlocking { content.createPost(owner, placeId) }
        val pinned = report("POST", pinnedPost, payload, createdAt = Instant.now().minus(Duration.ofDays(100)))
        runBlocking { content.action("POST", pinnedPost, owner, operator.id, Instant.now(), reportIds = listOf(pinned.id)) }

        assertThat(body(expired.snapshotId, 404).first["code"].asString()).isEqualTo("NOT_FOUND")
        assertThat(body(UUID.randomUUID(), 404).first["code"].asString()).isEqualTo("NOT_FOUND")
        assertThat(snapshot(pinned.snapshotId)["targetId"].asString()).isEqualTo(pinnedPost.toString())
    }

    @Test
    @DisplayName("SUPERADMIN이 아니면 증빙이 있어도 403이다")
    fun requiresOperatePermission() {
        val placeId = runBlocking { content.createPlace() }
        val post = runBlocking { content.createPost(owner, placeId) }
        val stored = report("POST", post, """{"schemaVersion":1,"content":{"placeId":"$placeId","text":"본문"},"photos":[]}""")
        val noRole = sessionOf(runBlocking { admins.createAdmin(activeRoles = emptySet()) }.id)

        val (body, raw) = body(stored.snapshotId, 403, noRole)

        assertThat(body["code"].asString()).isEqualTo("FORBIDDEN")
        assertThat(raw).doesNotContain("본문")
    }

    @Test
    @DisplayName("알 수 없는 형식의 증빙은 계약에 없는 값을 내보내지 않고 500이며, 응답에 증빙 원문이 없다")
    fun rejectsUnknownPayload() {
        val placeId = runBlocking { content.createPlace() }
        val unknownVersion = runBlocking { content.createPost(owner, placeId) }
        val missingField = runBlocking { content.createPost(owner, placeId) }
        val v2 = report("POST", unknownVersion, """{"schemaVersion":2,"content":{"placeId":"$placeId","text":"원문A"},"photos":[]}""")
        val broken = report("POST", missingField, """{"schemaVersion":1,"content":{"text":"원문B"},"photos":[]}""")

        listOf(v2 to "원문A", broken to "원문B").forEach { (stored, text) ->
            val (_, raw) = body(stored.snapshotId, 500)
            assertThat(raw).doesNotContain(text)
        }
    }

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun database(registry: DynamicPropertyRegistry) = PostgresTestDatabase.registerR2dbc(registry)
    }
}
