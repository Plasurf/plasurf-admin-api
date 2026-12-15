package com.plasurf.adminapi.dashboard.adapter.inbound.web

import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.support.AdminFixtures
import com.plasurf.adminapi.support.ModerationFixtures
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
import java.net.URI
import java.net.URLEncoder
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

// 관리자 홈 운영 요약을 실제 PostgreSQL로 확인한다. 집계는 DB 전체를 세므로 같은 요청 사이의 차이와 목록 API와의 일치를 본다.
// plasurf-docs design/api/admin.md "관리자 홈 운영 요약", design/data-model.md `moderation_actions` "관리자 홈 집계"
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DashboardSummaryApiTest {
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

    private fun json(uri: String): JsonNode =
        jsonMapper.readTree(
            get(uri)
                .expectStatus()
                .isOk
                .expectHeader()
                .valueEquals(HttpHeaders.CACHE_CONTROL, "no-store, private")
                .expectBody()
                .returnResult()
                .responseBodyContent!!,
        )

    private fun summary() = json("/api/v1/dashboard/summary")

    private fun countAll(path: String): Long {
        val separator = if ('?' in path) "&" else "?"
        var total = 0L
        var cursor: String? = null
        do {
            val page = json("$path${separator}limit=100" + (cursor?.let { "&cursor=${URLEncoder.encode(it, Charsets.UTF_8)}" } ?: ""))
            total += page["items"].size()
            cursor = page["nextCursor"].takeUnless { it.isNull }?.asString()
        } while (cursor != null)
        return total
    }

    @Test
    @DisplayName("제한 없는 신고 대상 수는 restricted=false 목록과, 활성 제한 수는 activeOnly=true 목록과 같다")
    fun matchesListScopes() {
        val reported = Instant.parse("2020-01-01T00:00:00Z")
        val owner = runBlocking { content.createMember() }
        val reporter = runBlocking { content.createMember() }
        runBlocking {
            val place = content.createPlace()
            // 보관 중인 신고, 기한이 지난 신고, 근거 없는 제한, 프로필만 제한된 게시글 신고를 섞어 둔다.
            content.report("POST", content.createPost(owner, place), owner, reporter, Instant.parse("9000-06-01T00:00:00Z"))
            content.report("POST", content.createPost(owner, place), owner, reporter, reported)
            content.action("POST", content.createPost(owner, place), owner, operator.id, reported)
            content.report("PROFILE", owner.profileId, owner, reporter, Instant.parse("9000-06-01T00:00:00Z"))
            content.action("PROFILE", owner.profileId, owner, operator.id, reported)
        }

        val body = summary()

        assertThat(body.propertyNames())
            .containsExactlyInAnyOrder("unrestrictedReportTargetCount", "activeRestrictionCount", "temporarilyClosedPlaceCount")
        assertThat(body["unrestrictedReportTargetCount"].asLong()).isEqualTo(countAll("/api/v1/report-targets?restricted=false"))
        assertThat(body["activeRestrictionCount"].asLong()).isEqualTo(countAll("/api/v1/moderation-actions?activeOnly=true"))
    }

    @Test
    @DisplayName("신고 대상이 생기면 제한 없는 대상 수가 늘고, 대상에 제한을 걸면 활성 제한 수로 옮겨 가며, 휴업 장소를 센다")
    fun countsChanges() {
        val owner = runBlocking { content.createMember() }
        val reporter = runBlocking { content.createMember() }
        val place = runBlocking { content.createPlace() }
        val post = runBlocking { content.createPost(owner, place) }
        val before = summary()

        runBlocking { content.report("POST", post, owner, reporter, Instant.parse("9000-07-01T00:00:00Z")) }
        val reportedSummary = summary()
        runBlocking {
            content.action("POST", post, owner, operator.id, Instant.parse("9000-07-01T00:00:01Z"))
            content.setBusinessStatus(place, "TEMPORARILY_CLOSED")
            content.createPlace(businessStatus = "CLOSED")
        }
        val restrictedSummary = summary()

        fun diff(
            after: JsonNode,
            from: JsonNode,
            field: String,
        ) = after[field].asLong() - from[field].asLong()
        assertThat(diff(reportedSummary, before, "unrestrictedReportTargetCount")).isEqualTo(1)
        assertThat(diff(restrictedSummary, reportedSummary, "unrestrictedReportTargetCount")).isEqualTo(-1)
        assertThat(diff(restrictedSummary, reportedSummary, "activeRestrictionCount")).isEqualTo(1)
        assertThat(diff(restrictedSummary, reportedSummary, "temporarilyClosedPlaceCount")).isEqualTo(1)
    }

    @Test
    @DisplayName("SUPERADMIN이 아니면 403 FORBIDDEN이다")
    fun rejectsWithoutOperatePermission() {
        val token = sessionOf(runBlocking { admins.createAdmin(activeRoles = emptySet()) }.id)

        get("/api/v1/dashboard/summary", token).expectStatus().isForbidden
    }

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun database(registry: DynamicPropertyRegistry) = PostgresTestDatabase.registerR2dbc(registry)
    }
}
