package com.plasurf.adminapi.account.adapter.inbound.web

import com.plasurf.adminapi.auth.domain.AdminAccountStatus
import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.support.AdminFixtures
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

// 관리자 목록·상세·역할 이력 조회를 실제 PostgreSQL(plasurf-infra 마이그레이션 적용)로 확인한다.
// plasurf-docs design/api/admin.md "관리자 초대와 역할", design/api/README.md "페이지 조회", CONTRACT-GAP(#38)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AdminAccountQueryApiTest {
    @LocalServerPort
    private var port: Int = 0

    @Autowired
    private lateinit var database: R2dbcDatabase

    @Autowired
    private lateinit var jsonMapper: JsonMapper

    private val fixtures by lazy { AdminFixtures(database) }

    /** 관리자 관리 권한이 있는 조회자와 그 세션 토큰. */
    private val manager by lazy { runBlocking { fixtures.createAdmin(activeRoles = setOf(AdminRole.SUPERADMIN)) } }
    private val managerToken by lazy { sessionOf(manager.id) }

    private fun sessionOf(adminId: UUID): String {
        val now = Instant.now().truncatedTo(ChronoUnit.MICROS)
        return runBlocking { fixtures.createSession(adminId, now, now.plus(Duration.ofMinutes(30)), now.plus(Duration.ofHours(8))).token }
    }

    private fun get(
        uri: String,
        token: String = managerToken,
    ) = WebTestClient
        .bindToServer()
        .baseUrl("http://localhost:$port")
        .build()
        .get()
        // 문자열 URI를 넘기면 WebTestClient가 이미 인코딩한 값(%40)을 한 번 더 인코딩한다. 만든 URI를 그대로 넘긴다.
        .uri(URI.create("http://localhost:$port$uri"))
        .cookie("plasurf_admin_session", token)
        .exchange()

    private fun json(
        uri: String,
        token: String = managerToken,
    ): JsonNode {
        val body =
            get(uri, token)
                .expectStatus()
                .isOk
                .expectHeader()
                .valueEquals(HttpHeaders.CACHE_CONTROL, "no-store, private")
                .expectBody()
                .returnResult()
                .responseBodyContent!!
        return jsonMapper.readTree(body)
    }

    private fun errorCode(
        uri: String,
        status: Int,
        token: String = managerToken,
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

    private fun ids(page: JsonNode) = (0 until page["items"].size()).map { page["items"][it]["id"].asString() }

    // 다른 테스트의 계정은 1시간 전에 만들어진다. 이 테스트의 계정만 먼 미래 시각으로 넣어 목록 맨 앞에 오게 한다.
    @Test
    @DisplayName("목록은 발급 시각 최신순, 같으면 ID 내림차순이고 nextCursor로 다음 페이지를 이어 읽는다")
    fun listsNewestFirstAcrossPages() {
        val base = Instant.parse("9000-01-01T00:00:00Z")
        val newest = runBlocking { fixtures.createAdmin(createdAt = base.plusSeconds(10)) }
        val tied = runBlocking { listOf(fixtures.createAdmin(createdAt = base), fixtures.createAdmin(createdAt = base)) }
        // PostgreSQL의 uuid 정렬은 바이트 순서라 소문자 문자열 순서와 같다.
        val tiedDescending = tied.map { it.id.toString() }.sortedDescending()

        val first = json("/api/v1/admins?limit=2")
        val second = json("/api/v1/admins?limit=2&cursor=${encode(first["nextCursor"].asString())}")

        assertThat(ids(first)).containsExactly(newest.id.toString(), tiedDescending[0])
        assertThat(ids(second).first()).isEqualTo(tiedDescending[1])
    }

    @Test
    @DisplayName("email은 앞뒤 공백과 대소문자를 정리해 정확히 일치하는 계정만 찾고, 초대 계정은 활성 초대 링크와 발송 상태를 보여 준다")
    fun filtersByEmailAndShowsInvitation() {
        val issuedAt = Instant.parse("2026-12-01T00:00:00Z")
        val updatedAt = Instant.parse("2026-12-01T00:00:05Z")
        val invited =
            runBlocking {
                fixtures.createAdmin(
                    status = AdminAccountStatus.INVITED,
                    emailLocalPart = "Invited",
                    invitationDelivery = "ACCEPTED" to updatedAt,
                )
            }
        runBlocking {
            // 표시할 것은 활성화한 미사용·미폐기 링크 하나다. 만료됐어도 보여 준다.
            fixtures.createInvitationLink(invited.id, issuedAt, issuedAt.plusSeconds(5), issuedAt.plus(Duration.ofHours(24)), manager.id)
            fixtures.createInvitationLink(invited.id, issuedAt.plusSeconds(60), null, null, manager.id)
            fixtures.createInvitationLink(
                invited.id,
                issuedAt.minusSeconds(60),
                issuedAt.minusSeconds(55),
                issuedAt.plus(Duration.ofHours(23)),
                manager.id,
                revokedAt = issuedAt,
            )
        }

        val page = json("/api/v1/admins?email=${encode("  ${invited.email.uppercase()} ")}")

        assertThat(page["items"].size()).isEqualTo(1)
        assertThat(page["nextCursor"].isNull).isTrue()
        val item = page["items"][0]
        assertThat(item["id"].asString()).isEqualTo(invited.id.toString())
        assertThat(item["email"].asString()).isEqualTo(invited.email)
        assertThat(item["status"].asString()).isEqualTo("invited")
        val roleCodes = item["roleCodes"]
        assertThat((0 until roleCodes.size()).map { roleCodes[it].asString() }).containsExactly("SUPERADMIN")
        assertThat(item["invitation"]["issuedAt"].asString()).isEqualTo(issuedAt.toString())
        assertThat(item["invitation"]["expiresAt"].asString()).isEqualTo(issuedAt.plus(Duration.ofHours(24)).toString())
        assertThat(item["invitationDelivery"]["status"].asString()).isEqualTo("accepted")
        assertThat(item["invitationDelivery"]["updatedAt"].asString()).isEqualTo(updatedAt.toString())
    }

    @Test
    @DisplayName("활성 계정은 초대 링크가 null이고 발송 상태는 최신 초대 시도를 보여 주며, 발송 시도가 없으면 null이다. 일치하는 계정이 없으면 빈 페이지다")
    fun activeAccountShowsDeliveryButNoInvitation() {
        val updatedAt = Instant.parse("2026-12-06T00:00:00Z")
        val invitedBefore = runBlocking { fixtures.createAdmin(invitationDelivery = "ACCEPTED" to updatedAt) }
        val neverInvited = runBlocking { fixtures.createAdmin() }
        runBlocking {
            // 활성 계정의 초대 링크는 이미 사용됐다. 사용한 링크는 표시하지 않는다.
            fixtures.createInvitationLink(
                invitedBefore.id,
                updatedAt,
                updatedAt,
                updatedAt.plus(Duration.ofHours(24)),
                manager.id,
                consumedAt = updatedAt.plusSeconds(60),
            )
        }

        val item = json("/api/v1/admins?email=${encode(invitedBefore.email)}")["items"][0]
        val bare = json("/api/v1/admins?email=${encode(neverInvited.email)}")["items"][0]
        val empty = json("/api/v1/admins?email=${encode("nobody-${UUID.randomUUID()}@example.com")}")

        assertThat(item["status"].asString()).isEqualTo("active")
        assertThat(item.has("invitation") && item["invitation"].isNull).isTrue()
        assertThat(item["invitationDelivery"]["status"].asString()).isEqualTo("accepted")
        assertThat(item["invitationDelivery"]["updatedAt"].asString()).isEqualTo(updatedAt.toString())
        assertThat(bare.has("invitationDelivery") && bare["invitationDelivery"].isNull).isTrue()
        assertThat(empty["items"].size()).isZero()
        assertThat(empty["nextCursor"].isNull).isTrue()
    }

    @Test
    @DisplayName("상세는 활성화 시각과 표시 중인 초대 링크의 발급자를 보여 준다")
    fun detailShowsActivationAndIssuer() {
        val issuedAt = Instant.parse("2026-12-02T00:00:00Z")
        val invited = runBlocking { fixtures.createAdmin(status = AdminAccountStatus.INVITED) }
        val active = runBlocking { fixtures.createAdmin() }
        runBlocking {
            fixtures.createInvitationLink(invited.id, issuedAt, issuedAt, issuedAt.plus(Duration.ofHours(24)), manager.id)
        }

        val invitedDetail = json("/api/v1/admins/${invited.id}")
        val activeDetail = json("/api/v1/admins/${active.id}")

        assertThat(invitedDetail["activatedAt"].isNull).isTrue()
        assertThat(invitedDetail["invitationIssuedBy"]["id"].asString()).isEqualTo(manager.id.toString())
        assertThat(invitedDetail["invitationIssuedBy"]["email"].asString()).isEqualTo(manager.email)
        assertThat(activeDetail["activatedAt"].isNull).isFalse()
        assertThat(activeDetail.has("invitationIssuedBy") && activeDetail["invitationIssuedBy"].isNull).isTrue()
    }

    @Test
    @DisplayName("역할 이력은 부여 시각 최신순이고 재부여는 별도 항목이며, 초기 시스템 부여의 grantedBy는 null이다")
    fun roleHistoryIsNewestFirst() {
        val target = runBlocking { fixtures.createAdmin(activeRoles = emptySet()) }
        val t = Instant.parse("2026-12-03T00:00:00Z")
        val first =
            runBlocking {
                fixtures.grantRole(
                    target.id,
                    AdminRole.SUPERADMIN,
                    t,
                    grantedBy = manager.id,
                    revokedAt = t.plusSeconds(60),
                    revokedBy = manager.id,
                )
            }
        val regranted = runBlocking { fixtures.grantRole(target.id, AdminRole.SUPERADMIN, t.plusSeconds(120)) }
        val owner = runBlocking { fixtures.grantRole(target.id, AdminRole.OWNER, t.plusSeconds(30), revokedAt = t.plusSeconds(40)) }

        val page1 = json("/api/v1/admins/${target.id}/role-assignments?limit=2")
        val page2 = json("/api/v1/admins/${target.id}/role-assignments?limit=2&cursor=${encode(page1["nextCursor"].asString())}")

        assertThat(ids(page1)).containsExactly(regranted.toString(), owner.toString())
        assertThat(ids(page2)).containsExactly(first.toString())
        assertThat(page2["nextCursor"].isNull).isTrue()
        val latest = page1["items"][0]
        assertThat(latest["grantedBy"].isNull).isTrue()
        assertThat(latest["revokedAt"].isNull).isTrue()
        assertThat(latest["revokedBy"].isNull).isTrue()
        val revoked = page2["items"][0]
        assertThat(revoked["roleCode"].asString()).isEqualTo("SUPERADMIN")
        assertThat(revoked["grantedBy"]["email"].asString()).isEqualTo(manager.email)
        assertThat(revoked["revokedBy"]["id"].asString()).isEqualTo(manager.id.toString())
        assertThat(revoked["revokedAt"].asString()).isEqualTo(t.plusSeconds(60).toString())
    }

    // 모르는 코드가 limit + 1번째 행이면, 읽은 뒤 거를 때 다음 페이지가 있는데도 nextCursor가 null이 된다.
    @Test
    @DisplayName("계약에 없는 역할 코드는 현재 역할과 이력에서 빼고, 그래도 다음 페이지를 끝까지 이어 읽는다")
    fun unknownRoleCodesDoNotCutPages() {
        val target = runBlocking { fixtures.createAdmin(activeRoles = emptySet()) }
        val t = Instant.parse("2026-12-07T00:00:00Z")
        val newer =
            runBlocking {
                listOf(20L, 10L).map {
                    fixtures.grantRole(target.id, AdminRole.SUPERADMIN, t.plusSeconds(it), revokedAt = t.plusSeconds(it + 1))
                }
            }
        runBlocking { fixtures.grantUnknownRole(target.id, "TEST_UNKNOWN_ROLE", t.plusSeconds(5)) }
        val oldest = runBlocking { fixtures.grantRole(target.id, AdminRole.SUPERADMIN, t) }

        val page1 = json("/api/v1/admins/${target.id}/role-assignments?limit=2")
        val page2 = json("/api/v1/admins/${target.id}/role-assignments?limit=2&cursor=${encode(page1["nextCursor"].asString())}")
        val roleCodes = json("/api/v1/admins/${target.id}")["roleCodes"]

        assertThat(ids(page1)).containsExactly(newer[0].toString(), newer[1].toString())
        assertThat(ids(page2)).containsExactly(oldest.toString())
        assertThat(page2["nextCursor"].isNull).isTrue()
        assertThat((0 until roleCodes.size()).map { roleCodes[it].asString() }).containsExactly("SUPERADMIN")
    }

    @Test
    @DisplayName("대상 관리자가 없으면 상세와 역할 이력은 404 NOT_FOUND다")
    fun missingTargetIsNotFound() {
        val missing = UUID.randomUUID()

        assertThat(errorCode("/api/v1/admins/$missing", 404)).isEqualTo("NOT_FOUND")
        assertThat(errorCode("/api/v1/admins/$missing/role-assignments", 404)).isEqualTo("NOT_FOUND")
    }

    // 권한을 대상 존재보다 먼저 봐서, 권한 없는 관리자에게 계정 존재가 403과 404의 차이로 드러나지 않는다.
    @Test
    @DisplayName("관리자 관리 권한이 없으면 대상이 있든 없든 세 조회 모두 403 FORBIDDEN이다")
    fun withoutPermissionIsForbidden() {
        val noRole = runBlocking { fixtures.createAdmin(activeRoles = emptySet()) }
        val token = sessionOf(noRole.id)

        listOf(
            "/api/v1/admins",
            "/api/v1/admins/${manager.id}",
            "/api/v1/admins/${UUID.randomUUID()}",
            "/api/v1/admins/${manager.id}/role-assignments",
            "/api/v1/admins/${UUID.randomUUID()}/role-assignments",
        ).forEach { uri -> assertThat(errorCode(uri, 403, token)).`as`(uri).isEqualTo("FORBIDDEN") }
    }

    @Test
    @DisplayName("limit·email·경로 형식이 틀리면 VALIDATION_FAILED이고, 잘못되거나 다른 범위의 커서는 INVALID_CURSOR다")
    fun rejectsInvalidPageInput() {
        val other = runBlocking { fixtures.createAdmin() }
        val otherToken = sessionOf(other.id)
        val target = runBlocking { fixtures.createAdmin() }
        runBlocking {
            repeat(2) {
                fixtures.grantRole(
                    target.id,
                    AdminRole.SUPERADMIN,
                    Instant.parse("2026-12-04T00:00:00Z").plusSeconds(it.toLong()),
                    revokedAt = Instant.parse("2026-12-05T00:00:00Z"),
                )
            }
        }
        val listCursor = json("/api/v1/admins?limit=1")["nextCursor"].asString()
        val historyCursor = json("/api/v1/admins/${target.id}/role-assignments?limit=1")["nextCursor"].asString()

        listOf(
            "/api/v1/admins?limit=0",
            "/api/v1/admins?limit=101",
            "/api/v1/admins?limit=1.5",
            "/api/v1/admins?email=not-an-email",
            "/api/v1/admins/not-a-uuid",
        ).forEach { uri -> assertThat(errorCode(uri, 400)).`as`(uri).isEqualTo("VALIDATION_FAILED") }
        listOf(
            "/api/v1/admins?cursor=garbage" to managerToken,
            "/api/v1/admins?cursor=${encode(listCursor)}" to otherToken,
            "/api/v1/admins?email=${encode(manager.email)}&cursor=${encode(listCursor)}" to managerToken,
            "/api/v1/admins/${manager.id}/role-assignments?cursor=${encode(historyCursor)}" to managerToken,
            "/api/v1/admins/${target.id}/role-assignments?cursor=${encode(listCursor)}" to managerToken,
        ).forEach { (uri, token) -> assertThat(errorCode(uri, 400, token)).`as`(uri).isEqualTo("INVALID_CURSOR") }
    }

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun database(registry: DynamicPropertyRegistry) = PostgresTestDatabase.registerR2dbc(registry)
    }
}
