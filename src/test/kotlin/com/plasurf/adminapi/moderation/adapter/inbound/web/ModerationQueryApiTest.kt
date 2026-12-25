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
import java.math.BigDecimal
import java.net.URI
import java.net.URLEncoder
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

// 신고·노출 조치 조회를 실제 PostgreSQL(plasurf-infra 마이그레이션 적용)로 확인한다.
// plasurf-docs design/api/admin.md "신고 증빙과 노출 제한", design/data-model.md 5절
//
// 테스트끼리 DB를 함께 쓴다. 목록은 끝까지 넘겨 읽은 뒤 이 테스트가 만든 대상·신고만 골라 순서를 본다.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ModerationQueryApiTest {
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
        uri: String,
        token: String = operatorToken,
    ) = WebTestClient
        .bindToServer()
        .baseUrl("http://localhost:$port")
        .build()
        .get()
        .uri(URI.create("http://localhost:$port$uri"))
        .cookie("plasurf_admin_session", token)
        .exchange()

    private fun json(
        uri: String,
        token: String = operatorToken,
    ): JsonNode =
        jsonMapper.readTree(
            get(uri, token)
                .expectStatus()
                .isOk
                .expectHeader()
                .valueEquals(HttpHeaders.CACHE_CONTROL, "no-store, private")
                .expectBody()
                .returnResult()
                .responseBodyContent!!,
        )

    private fun errorCode(
        uri: String,
        status: Int,
        token: String = operatorToken,
    ): String =
        jsonMapper
            .readTree(
                get(uri, token)
                    .expectStatus()
                    .isEqualTo(status)
                    .expectBody()
                    .returnResult()
                    .responseBodyContent!!,
            )["code"]
            .asString()

    private fun encode(value: String) = URLEncoder.encode(value, Charsets.UTF_8).replace("+", "%20")

    /** 목록을 [limit]씩 끝까지 읽는다. 커서로 이어 읽은 항목 전체를 순서대로 돌려준다. */
    private fun allPages(
        path: String,
        limit: Int = 100,
    ): List<JsonNode> {
        val separator = if ('?' in path) "&" else "?"
        val items = mutableListOf<JsonNode>()
        var cursor: String? = null
        do {
            val page = json("$path${separator}limit=$limit" + (cursor?.let { "&cursor=${encode(it)}" } ?: ""))
            page["items"].forEach(items::add)
            cursor = page["nextCursor"].takeUnless { it.isNull }?.asString()
        } while (cursor != null)
        return items
    }

    private fun targetsAmong(
        query: String,
        ids: Collection<UUID>,
        limit: Int = 100,
    ): List<JsonNode> {
        val wanted = ids.map { it.toString() }.toSet()
        return allPages("/api/v1/report-targets$query", limit).filter { it["targetId"].asString() in wanted }
    }

    /** JSON 배열의 문자열 값. [field]가 있으면 항목의 그 필드 값이다. */
    private fun strings(
        array: JsonNode,
        field: String? = null,
    ): List<String> = (0 until array.size()).map { i -> (field?.let { array[i][it] } ?: array[i]).asString() }

    private fun member(nickname: String? = "닉네임") = runBlocking { content.createMember(nickname) }

    // 권한을 대상 존재보다 먼저 봐서, 권한 없는 관리자에게 신고가 있는지가 403과 404의 차이로 드러나지 않는다.
    @Test
    @DisplayName("SUPERADMIN이 아니면 대상이 있든 없든 모든 조회가 403 FORBIDDEN이다")
    fun rejectsWithoutOperatePermission() {
        val owner = member()
        val post = runBlocking { content.createPost(owner, content.createPlace()) }
        val report = runBlocking { content.report("POST", post, owner, member(), Instant.parse("9100-01-01T00:00:00Z")) }
        val token = sessionOf(runBlocking { admins.createAdmin(activeRoles = emptySet()) }.id)

        listOf(
            "/api/v1/report-targets",
            "/api/v1/reports",
            "/api/v1/reports/${report.id}",
            "/api/v1/reports/${UUID.randomUUID()}",
            "/api/v1/reports/summary?targetType=post&targetId=$post",
            "/api/v1/moderation-actions?activeOnly=true",
            "/api/v1/moderation-actions?targetType=post&targetId=$post",
        ).forEach { uri -> assertThat(errorCode(uri, 403, token)).`as`(uri).isEqualTo("FORBIDDEN") }
    }

    @Test
    @DisplayName("대상별 신고 목록은 버전을 통틀어 대상마다 한 행이고, 신고 수·고유 신고 계정 수·최근 접수·다음 파기 시각과 미리보기를 준다")
    fun groupsReportsByTarget() {
        val base = Instant.parse("9100-01-01T00:00:00Z")
        val owner = member(nickname = null)
        val first = member()
        val second = member()
        val secondOther = runBlocking { content.addProfile(second) }
        val place = runBlocking { content.createPlace(name = "그룹 테스트 장소") }
        val post = runBlocking { content.createPost(owner, place) }
        val review = runBlocking { content.createReview(owner, place, BigDecimal("4.5")) }
        runBlocking {
            content.report("POST", post, owner, first, base.plusSeconds(1))
            content.report("POST", post, owner, second, base.plusSeconds(2))
            // 같은 계정의 다른 프로필이 새 버전을 신고했다. 신고는 따로 세고 고유 신고 계정은 하나로 센다.
            content.report("POST", post, owner, secondOther, base.plusSeconds(3), version = 2)
            content.report("REPRESENTATIVE_REVIEW", review, owner, first, base.plusSeconds(2))
            content.report("PROFILE", owner.profileId, owner, first, base.plusSeconds(3))
        }

        // limit=1로 끝까지 넘겨 커서가 대상 단위로 이어지는지도 본다.
        val rows = targetsAmong("", listOf(post, review, owner.profileId), limit = 1)

        // latestReportedAt이 같으면 targetType 오름차순(post, profile, review).
        assertThat(rows.map { it["targetType"].asString() }).containsExactly("post", "profile", "review")
        val postRow = rows[0]
        assertThat(postRow["targetId"].asString()).isEqualTo(post.toString())
        assertThat(postRow["reportCount"].asLong()).isEqualTo(3)
        assertThat(postRow["uniqueReporterAccountCount"].asLong()).isEqualTo(2)
        assertThat(Instant.parse(postRow["latestReportedAt"].asString())).isEqualTo(base.plusSeconds(3))
        assertThat(Instant.parse(postRow["nextPurgeAt"].asString())).isEqualTo(base.plusSeconds(1).plus(90, ChronoUnit.DAYS))
        assertThat(postRow["activeRestrictionId"].isNull).isTrue()
        assertThat(postRow["targetPreview"]["place"]["id"].asString()).isEqualTo(place.toString())
        assertThat(postRow["targetPreview"]["place"]["name"].asString()).isEqualTo("그룹 테스트 장소")
        assertThat(postRow["targetPreview"].propertyNames()).containsExactly("place")

        val profileRow = rows[1]
        assertThat(profileRow["targetPreview"]["username"].asString()).isEqualTo(owner.username)
        assertThat(profileRow["targetPreview"].has("nickname")).isTrue()
        assertThat(profileRow["targetPreview"]["nickname"].isNull).isTrue()

        val reviewRow = rows[2]
        assertThat(reviewRow["targetPreview"]["rating"].decimalValue()).isEqualByComparingTo("4.5")
        assertThat(reviewRow["targetPreview"]["place"]["name"].asString()).isEqualTo("그룹 테스트 장소")
    }

    @Test
    @DisplayName("restricted는 대상에 직접 걸린 활성 제한으로만 가르고, 프로필 제한은 그 프로필의 게시글을 제한 중으로 만들지 않는다")
    fun filtersByDirectRestriction() {
        val base = Instant.parse("9200-01-01T00:00:00Z")
        val owner = member()
        val reporter = member()
        val post = runBlocking { content.createPost(owner, content.createPlace()) }
        val endedPost = runBlocking { content.createPost(owner, content.createPlace()) }
        val restrictionId =
            runBlocking {
                content.report("POST", post, owner, reporter, base)
                content.report("POST", endedPost, owner, reporter, base)
                val profileReport = content.report("PROFILE", owner.profileId, owner, reporter, base)
                // 종료된 제한은 제한 중이 아니다.
                val ended = content.action("POST", endedPost, owner, operator.id, base.plusSeconds(1))
                content.endRestriction(ended, base.plusSeconds(2))
                content.action("PROFILE", owner.profileId, owner, operator.id, base.plusSeconds(1), reportIds = listOf(profileReport.id))
            }
        val ids = listOf(post, endedPost, owner.profileId)

        val restricted = targetsAmong("?restricted=true", ids)
        val unrestricted = targetsAmong("?restricted=false", ids)
        val all = targetsAmong("", ids)
        val postsOnly = targetsAmong("?targetType=post", ids)

        assertThat(restricted.map { it["targetId"].asString() }).containsExactly(owner.profileId.toString())
        assertThat(restricted.single()["activeRestrictionId"].asString()).isEqualTo(restrictionId.toString())
        assertThat(unrestricted.map { it["targetId"].asString() }).containsExactlyInAnyOrder(post.toString(), endedPost.toString())
        assertThat(all).hasSize(3)
        assertThat(postsOnly.map { it["targetType"].asString() }).containsOnly("post").hasSize(2)
    }

    @Test
    @DisplayName("보관 기한이 지난 신고는 보이지 않고, 적용 중인 제한의 근거면 retainUntil이 null, 종료된 조치의 근거면 조치 기한까지 남는다")
    fun appliesRetention() {
        val reported = Instant.parse("2020-01-01T00:00:00Z")
        val owner = member()
        val reporter = member()
        val expiredPost = runBlocking { content.createPost(owner, content.createPlace()) }
        val pinnedPost = runBlocking { content.createPost(owner, content.createPlace()) }
        val extendedPost = runBlocking { content.createPost(owner, content.createPlace()) }
        val actionRetain = Instant.parse("9300-01-01T00:00:00Z")
        val (expired, pinned, extended) =
            runBlocking {
                Triple(
                    content.report("POST", expiredPost, owner, reporter, reported),
                    content.report("POST", pinnedPost, owner, reporter, reported),
                    content.report("POST", extendedPost, owner, reporter, reported),
                )
            }
        val (activeId, endedId, staleId) =
            runBlocking {
                val active = content.action("POST", pinnedPost, owner, operator.id, reported, reportIds = listOf(pinned.id))
                val ended = content.action("POST", extendedPost, owner, operator.id, reported, reportIds = listOf(extended.id))
                content.endRestriction(ended, reported.plusSeconds(60), retainUntil = actionRetain)
                // 기한이 지난 조치는 신고 상세의 연결에서도 빠진다.
                val stale =
                    content.action(
                        "POST",
                        extendedPost,
                        owner,
                        operator.id,
                        reported.minusSeconds(60),
                        reportIds = listOf(extended.id),
                    )
                content.endRestriction(stale, reported.minusSeconds(30), retainUntil = reported)
                Triple(active, ended, stale)
            }

        assertThat(errorCode("/api/v1/reports/${expired.id}", 404)).isEqualTo("NOT_FOUND")
        assertThat(json("/api/v1/reports?targetType=post&targetId=$expiredPost")["items"].size()).isZero()
        assertThat(json("/api/v1/reports/summary?targetType=post&targetId=$expiredPost")["reportCount"].asLong()).isZero()
        assertThat(targetsAmong("", listOf(expiredPost))).isEmpty()

        val pinnedDetail = json("/api/v1/reports/${pinned.id}")
        assertThat(pinnedDetail["retainUntil"].isNull).isTrue()
        assertThat(strings(pinnedDetail["actionIds"])).containsExactly(activeId.toString())
        assertThat(targetsAmong("", listOf(pinnedPost)).single()["nextPurgeAt"].isNull).isTrue()

        val extendedDetail = json("/api/v1/reports/${extended.id}")
        assertThat(Instant.parse(extendedDetail["retainUntil"].asString())).isEqualTo(actionRetain)
        assertThat(strings(extendedDetail["actionIds"])).containsExactly(endedId.toString()).doesNotContain(staleId.toString())

        val history = allPages("/api/v1/moderation-actions?targetType=post&targetId=$extendedPost")
        assertThat(history.map { it["id"].asString() }).containsExactly(endedId.toString())
    }

    @Test
    @DisplayName("신고 목록은 접수 시각 최신순, 같으면 ID 내림차순이고 ownerProfileId는 프로필 자체와 그 프로필이 쓴 콘텐츠의 신고를 찾는다")
    fun listsReportsWithFilters() {
        val at = Instant.parse("9400-01-01T00:00:00Z")
        val owner = member()
        val other = member()
        val reporter = member()
        val place = runBlocking { content.createPlace() }
        val post = runBlocking { content.createPost(owner, place) }
        val review = runBlocking { content.createReview(owner, place, null) }
        val otherPost = runBlocking { content.createPost(other, place) }
        val reports =
            runBlocking {
                listOf(
                    content.report("POST", post, owner, reporter, at),
                    content.report("PROFILE", owner.profileId, owner, reporter, at),
                    content.report("REPRESENTATIVE_REVIEW", review, owner, reporter, at.minusSeconds(1)),
                    content.report("POST", post, owner, other, at.minusSeconds(2), reason = "SEXUAL_CONTENT"),
                    content.report("POST", otherPost, other, reporter, at),
                )
            }
        val tied = reports.take(2).map { it.id.toString() }.sortedDescending()

        val byOwner = allPages("/api/v1/reports?ownerProfileId=${owner.profileId}", limit = 1)
        assertThat(byOwner.map { it["id"].asString() })
            .containsExactly(tied[0], tied[1], reports[2].id.toString(), reports[3].id.toString())

        val byTarget = json("/api/v1/reports?targetType=post&targetId=$post")["items"]
        assertThat(strings(byTarget, "id")).containsExactly(reports[0].id.toString(), reports[3].id.toString())
        val last = byTarget[1]
        assertThat(last["reason"].asString()).isEqualTo("sexualContent")
        assertThat(last["ownerProfileIdAtReport"].asString()).isEqualTo(owner.profileId.toString())
        assertThat(last["snapshotId"].asString()).isEqualTo(reports[3].snapshotId.toString())
        assertThat(Instant.parse(last["retainUntil"].asString())).isEqualTo(at.minusSeconds(2).plus(90, ChronoUnit.DAYS))

        val combined = json("/api/v1/reports?targetType=profile&ownerProfileId=${owner.profileId}")["items"]
        assertThat(strings(combined, "id")).containsExactly(reports[1].id.toString())
    }

    @Test
    @DisplayName("신고 상세는 신고 프로필·대상 버전(문자열)·설명·연결 조치를 더하고, 없는 신고는 404다")
    fun showsReportDetail() {
        val owner = member()
        val reporter = member()
        val post = runBlocking { content.createPost(owner, content.createPlace()) }
        val report =
            runBlocking {
                content.report("POST", post, owner, reporter, Instant.parse("9500-01-01T00:00:00Z"), version = 7, description = "설명")
            }

        val detail = json("/api/v1/reports/${report.id}")

        assertThat(detail["reporterProfileId"].asString()).isEqualTo(reporter.profileId.toString())
        assertThat(detail["targetVersion"].isString).isTrue()
        assertThat(detail["targetVersion"].asString()).isEqualTo("7")
        assertThat(detail["description"].asString()).isEqualTo("설명")
        assertThat(detail["actionIds"].size()).isZero()
        assertThat(detail["targetType"].asString()).isEqualTo("post")
        assertThat(errorCode("/api/v1/reports/${UUID.randomUUID()}", 404)).isEqualTo("NOT_FOUND")
    }

    @Test
    @DisplayName("대상별 신고 수는 신고 행 수와 고유 신고 계정 수이고, 신고가 없으면 0이며 필수 쿼리가 없거나 틀리면 400이다")
    fun countsReportsOfTarget() {
        val owner = member()
        val reporter = member()
        val reporterOther = runBlocking { content.addProfile(reporter) }
        runBlocking {
            content.report("PROFILE", owner.profileId, owner, reporter, Instant.parse("9500-01-01T00:00:00Z"))
            content.report("PROFILE", owner.profileId, owner, reporterOther, Instant.parse("9500-01-01T00:00:01Z"))
        }

        val counts = json("/api/v1/reports/summary?targetType=profile&targetId=${owner.profileId}")
        val none = json("/api/v1/reports/summary?targetType=review&targetId=${owner.profileId}")

        assertThat(counts["reportCount"].asLong()).isEqualTo(2)
        assertThat(counts["uniqueReporterAccountCount"].asLong()).isEqualTo(1)
        assertThat(counts["targetType"].asString()).isEqualTo("profile")
        assertThat(none["reportCount"].asLong()).isZero()
        assertThat(none["uniqueReporterAccountCount"].asLong()).isZero()
        listOf(
            "/api/v1/reports/summary?targetType=profile",
            "/api/v1/reports/summary?targetId=${owner.profileId}",
            "/api/v1/reports/summary?targetType=user&targetId=${owner.profileId}",
            "/api/v1/reports/summary?targetType=profile&targetId=nope",
        ).forEach { uri -> assertThat(errorCode(uri, 400)).`as`(uri).isEqualTo("VALIDATION_FAILED") }
    }

    @Test
    @DisplayName("미리보기는 원본이 삭제된 게시글·대표 리뷰·프로필이면 null이고, 활성 제한이 있어도 현재 정보를 준다")
    fun previewsCurrentContent() {
        val at = Instant.parse("9600-01-01T00:00:00Z")
        val owner = member()
        val deletedOwner = member()
        val reporter = member()
        val place = runBlocking { content.createPlace(name = "미리보기 장소") }
        val post = runBlocking { content.createPost(owner, place) }
        val deletedPost = runBlocking { content.createPost(owner, place) }
        val deletedReview = runBlocking { content.createReview(owner, place, BigDecimal("3.0")) }
        runBlocking {
            content.report("POST", post, owner, reporter, at)
            content.report("POST", deletedPost, owner, reporter, at)
            content.report("REPRESENTATIVE_REVIEW", deletedReview, owner, reporter, at)
            content.report("PROFILE", deletedOwner.profileId, deletedOwner, reporter, at)
            content.action("POST", post, owner, operator.id, at)
            content.deletePost(deletedPost)
            content.deleteReview(deletedReview)
            content.deleteProfile(deletedOwner.profileId)
        }

        val rows =
            targetsAmong(
                "",
                listOf(post, deletedPost, deletedReview, deletedOwner.profileId),
            ).associateBy { it["targetId"].asString() }

        assertThat(rows[post.toString()]!!["targetPreview"]["place"]["name"].asString()).isEqualTo("미리보기 장소")
        listOf(deletedPost, deletedReview, deletedOwner.profileId).forEach { id ->
            assertThat(rows[id.toString()]!!.has("targetPreview")).isTrue()
            assertThat(rows[id.toString()]!!["targetPreview"].isNull).`as`(id.toString()).isTrue()
        }
    }

    @Test
    @DisplayName("조치 이력은 최신순이고 해제 기록은 원래 제한을 가리키며, 활성 제한 목록에만 targetPreview가 있다")
    fun listsModerationActions() {
        val at = Instant.parse("9700-01-01T00:00:00Z")
        val owner = member()
        val reporter = member()
        val post = runBlocking { content.createPost(owner, content.createPlace(name = "조치 장소")) }
        val report = runBlocking { content.report("POST", post, owner, reporter, at) }
        val (first, release, current) =
            runBlocking {
                val first = content.action("POST", post, owner, operator.id, at.plusSeconds(1), reportIds = listOf(report.id))
                content.endRestriction(first, at.plusSeconds(2))
                val release =
                    content.action(
                        "POST",
                        post,
                        owner,
                        operator.id,
                        at.plusSeconds(2),
                        actionType = "RELEASE_VISIBILITY",
                        reversesActionId = first,
                        retainUntil = at.plusSeconds(2).plus(90, ChronoUnit.DAYS),
                    )
                val current = content.action("POST", post, owner, operator.id, at.plusSeconds(3), reason = "다시 제한")
                Triple(first, release, current)
            }

        val history = allPages("/api/v1/moderation-actions?targetType=post&targetId=$post", limit = 1)

        assertThat(history.map { it["id"].asString() }).containsExactly(current.toString(), release.toString(), first.toString())
        assertThat(history.none { it.has("targetPreview") }).isTrue()
        val (currentRow, releaseRow, firstRow) = history
        assertThat(currentRow["active"].asBoolean()).isTrue()
        assertThat(currentRow["actionType"].asString()).isEqualTo("restrictVisibility")
        assertThat(currentRow["reason"].asString()).isEqualTo("다시 제한")
        assertThat(currentRow["reportIds"].size()).isZero()
        assertThat(currentRow["retainUntil"].isNull).isTrue()
        assertThat(currentRow["endedAt"].isNull).isTrue()
        assertThat(releaseRow["actionType"].asString()).isEqualTo("releaseVisibility")
        assertThat(releaseRow["active"].asBoolean()).isFalse()
        assertThat(releaseRow["reversesActionId"].asString()).isEqualTo(first.toString())
        assertThat(releaseRow["endedAt"].isNull).isTrue()
        assertThat(firstRow["active"].asBoolean()).isFalse()
        assertThat(Instant.parse(firstRow["endedAt"].asString())).isEqualTo(at.plusSeconds(2))
        assertThat(strings(firstRow["reportIds"])).containsExactly(report.id.toString())

        val active =
            allPages("/api/v1/moderation-actions?activeOnly=true&targetType=post").filter {
                it["targetId"].asString() ==
                    post.toString()
            }
        assertThat(active.map { it["id"].asString() }).containsExactly(current.toString())
        assertThat(active.single()["targetPreview"]["place"]["name"].asString()).isEqualTo("조치 장소")
        assertThat(
            allPages("/api/v1/moderation-actions?activeOnly=true&targetType=profile").none {
                it["targetId"].asString() ==
                    post.toString()
            },
        ).isTrue()
    }

    @Test
    @DisplayName("activeOnly=true에 targetType과 targetId를 함께 보내면 그 대상의 활성 제한만 미리보기와 함께 돌려주고, 없으면 빈 목록이다")
    fun listsActiveRestrictionOfTarget() {
        val at = Instant.parse("9700-02-01T00:00:00Z")
        val owner = member()
        val (post, otherPost, releasedPost) =
            runBlocking { List(3) { content.createPost(owner, content.createPlace(name = "활성 제한 장소")) } }
        val current =
            runBlocking {
                val ended = content.action("POST", post, owner, operator.id, at)
                content.endRestriction(ended, at.plusSeconds(1))
                content.action("POST", otherPost, owner, operator.id, at)
                val released = content.action("POST", releasedPost, owner, operator.id, at)
                content.endRestriction(released, at.plusSeconds(1))
                content.action("POST", post, owner, operator.id, at.plusSeconds(2))
            }

        val page = json("/api/v1/moderation-actions?activeOnly=true&targetType=post&targetId=$post")

        assertThat(page["items"].size()).isEqualTo(1)
        assertThat(page["items"][0]["id"].asString()).isEqualTo(current.toString())
        assertThat(page["items"][0]["targetPreview"]["place"]["name"].asString()).isEqualTo("활성 제한 장소")
        assertThat(page["nextCursor"].isNull).isTrue()
        listOf("post&targetId=$releasedPost", "profile&targetId=$post").forEach { filter ->
            val empty = json("/api/v1/moderation-actions?activeOnly=true&targetType=$filter")
            assertThat(empty["items"].size()).`as`(filter).isZero()
            assertThat(empty["nextCursor"].isNull).`as`(filter).isTrue()
        }
    }

    @Test
    @DisplayName("조회 조건 형식이 틀리면 400 VALIDATION_FAILED, 다른 조건·다른 관리자의 커서는 400 INVALID_CURSOR다")
    fun rejectsInvalidQueries() {
        val owner = member()
        val reporter = member()
        runBlocking {
            content.report("PROFILE", owner.profileId, owner, reporter, Instant.parse("9800-01-01T00:00:00Z"))
            content.report("PROFILE", reporter.profileId, reporter, owner, Instant.parse("9800-01-01T00:00:00Z"))
        }
        listOf(
            "/api/v1/report-targets?restricted=yes",
            "/api/v1/report-targets?restricted=1",
            "/api/v1/report-targets?targetType=user",
            "/api/v1/report-targets?limit=0",
            "/api/v1/reports?targetId=nope",
            "/api/v1/reports?targetType=Post",
            "/api/v1/moderation-actions",
            "/api/v1/moderation-actions?targetType=post",
            "/api/v1/moderation-actions?activeOnly=true&targetId=${UUID.randomUUID()}",
            "/api/v1/moderation-actions?targetId=${UUID.randomUUID()}",
            "/api/v1/moderation-actions?activeOnly=maybe",
        ).forEach { uri -> assertThat(errorCode(uri, 400)).`as`(uri).isEqualTo("VALIDATION_FAILED") }

        val targetCursor = json("/api/v1/report-targets?restricted=false&limit=1")["nextCursor"].asString()
        val reportCursor = json("/api/v1/reports?limit=1")["nextCursor"].asString()
        val otherToken = sessionOf(runBlocking { admins.createAdmin(activeRoles = setOf(AdminRole.SUPERADMIN)) }.id)
        listOf(
            "/api/v1/report-targets?restricted=true&limit=1&cursor=${encode(targetCursor)}",
            "/api/v1/report-targets?limit=1&cursor=${encode(targetCursor)}",
            "/api/v1/reports?limit=1&cursor=${encode(targetCursor)}",
            "/api/v1/report-targets?restricted=false&limit=1&cursor=${encode(reportCursor)}",
            "/api/v1/reports?targetType=post&limit=1&cursor=${encode(reportCursor)}",
        ).forEach { uri -> assertThat(errorCode(uri, 400)).`as`(uri).isEqualTo("INVALID_CURSOR") }
        assertThat(errorCode("/api/v1/report-targets?restricted=false&limit=1&cursor=${encode(targetCursor)}", 400, otherToken))
            .isEqualTo("INVALID_CURSOR")
    }

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun database(registry: DynamicPropertyRegistry) = PostgresTestDatabase.registerR2dbc(registry)
    }
}
