package com.plasurf.adminapi.moderation.adapter.inbound.web

import com.plasurf.adminapi.moderation.adapter.outbound.persistence.ModerationActionWriteAdapter
import com.plasurf.adminapi.moderation.application.port.outbound.NewModerationAction
import com.plasurf.adminapi.moderation.domain.ModerationActionType
import com.plasurf.adminapi.moderation.domain.ReportTarget
import com.plasurf.adminapi.moderation.domain.ReportTargetType
import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.support.AdminFixtures
import com.plasurf.adminapi.support.ModerationFixtures
import com.plasurf.adminapi.support.ModerationFixtures.Member
import com.plasurf.adminapi.support.ModerationFixtures.MemberDeletion
import com.plasurf.adminapi.support.PostgresTestDatabase
import com.plasurf.adminapi.support.awaitBlockedByThisTransaction
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.TextColumnType
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.jetbrains.exposed.v1.r2dbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.r2dbc.transactions.suspendTransaction
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.reactive.server.WebTestClient
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

// 노출 제한·해제 기록을 실제 PostgreSQL(plasurf-infra 마이그레이션 적용)로 확인한다.
// plasurf-docs design/api/admin.md "노출 제한 또는 해제 기록", "조치 응답 형식", design/data-model.md moderation_actions,
// policies/product-policy.md "관리자 조치와 근거"
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ModerationActionApiTest {
    @LocalServerPort
    private var port: Int = 0

    @Autowired
    private lateinit var database: R2dbcDatabase

    @Autowired
    private lateinit var jsonMapper: JsonMapper

    private val admins by lazy { AdminFixtures() }
    private val content by lazy { ModerationFixtures() }

    private val operator by lazy { runBlocking { admins.createAdmin(activeRoles = setOf(AdminRole.SUPERADMIN)) } }
    private val operatorToken by lazy { admins.sessionOf(operator.id) }

    private fun call(
        method: HttpMethod,
        uri: String,
        body: String? = null,
        token: String = operatorToken,
        origin: String? = "https://admin.plasurf.com",
    ) = WebTestClient
        .bindToServer()
        .baseUrl("http://localhost:$port")
        .build()
        .method(method)
        .uri(uri)
        .cookie("plasurf_admin_session", token)
        .headers { h -> origin?.let { h.set(HttpHeaders.ORIGIN, it) } }
        .let { spec -> body?.let { spec.contentType(MediaType.APPLICATION_JSON).bodyValue(it) } ?: spec }
        .exchange()

    private fun record(
        body: Map<String, Any?>,
        token: String = operatorToken,
    ) = call(HttpMethod.POST, "/api/v1/moderation-actions", jsonMapper.writeValueAsString(body), token)

    private fun restrict(
        type: String,
        id: UUID,
        reason: String = "반복적인 스팸",
        reportIds: List<UUID>? = null,
    ) = record(
        mapOf(
            "targetType" to type,
            "targetId" to id,
            "actionType" to "restrictVisibility",
            "reason" to reason,
            "reportIds" to reportIds,
        ).filterValues { it != null },
    )

    private fun release(
        type: String,
        id: UUID,
        reversesActionId: UUID?,
        reason: String = "검토 후 해제",
    ) = record(
        mapOf(
            "targetType" to type,
            "targetId" to id,
            "actionType" to "releaseVisibility",
            "reason" to reason,
            "reversesActionId" to reversesActionId,
        ).filterValues { it != null },
    )

    private fun WebTestClient.ResponseSpec.body(status: Int): JsonNode =
        jsonMapper.readTree(
            expectStatus()
                .isEqualTo(status)
                .expectBody()
                .returnResult()
                .responseBodyContent!!,
        )

    private fun JsonNode.fieldErrors(): List<String> {
        val fields = this["fieldErrors"] ?: return emptyList()
        return (0 until fields.size()).map { "${fields[it]["field"].asString()}:${fields[it]["code"].asString()}" }
    }

    private fun history(
        type: String,
        id: UUID,
    ): JsonNode = call(HttpMethod.GET, "/api/v1/moderation-actions?targetType=$type&targetId=$id").body(200)["items"]

    private fun ids(array: JsonNode) = (0 until array.size()).map { array[it].asString() }

    private data class Fixture(
        val owner: Member,
        val reporter: Member,
        val postId: UUID,
    )

    private fun fixture(): Fixture {
        val owner = runBlocking { content.createMember() }
        val reporter = runBlocking { content.createMember() }
        val place = runBlocking { content.createPlace() }
        val post = runBlocking { content.createPost(owner, place) }
        return Fixture(owner, reporter, post)
    }

    private fun report(
        f: Fixture,
        type: String,
        id: UUID,
        createdAt: Instant = Instant.now().minus(Duration.ofDays(1)),
        retainUntil: Instant = createdAt.plus(90, ChronoUnit.DAYS),
        reporter: Member = f.reporter,
    ) = runBlocking { content.report(type, id, f.owner, reporter, createdAt, retainUntil = retainUntil) }.id

    @Test
    @DisplayName("제한하면 201이고 정규화한 근거·연결 신고와 함께 적용 중인 제한이 생기며, 이력 조회와 같은 모양이고 감사 이벤트가 남는다")
    fun restrictsVisibility() {
        val f = fixture()
        val reportId = report(f, "POST", f.postId)

        val body = restrict("post", f.postId, reason = "  반복 스팸 é  ", reportIds = listOf(reportId, reportId)).body(201)

        assertThat(body["targetType"].asString()).isEqualTo("post")
        assertThat(body["targetId"].asString()).isEqualTo(f.postId.toString())
        assertThat(body["actionType"].asString()).isEqualTo("restrictVisibility")
        assertThat(body["reason"].asString()).isEqualTo("반복 스팸 é")
        assertThat(ids(body["reportIds"])).containsExactly(reportId.toString())
        assertThat(body["active"].asBoolean()).isTrue()
        assertThat(body["reversesActionId"].isNull).isTrue()
        assertThat(body["endedAt"].isNull).isTrue()
        assertThat(body["retainUntil"].isNull).isTrue()
        assertThat(history("post", f.postId).single()).isEqualTo(body)
        val event = runBlocking { admins.auditEventsFor(f.postId) }.single()
        assertThat(event.type).isEqualTo("MODERATION_VISIBILITY_RESTRICTED")
        assertThat(event.payload).doesNotContain("반복 스팸")
        val payload = jsonMapper.readTree(event.payload)
        assertThat(payload["actor"]["type"].asString()).isEqualTo("ADMIN")
        assertThat(payload["actor"]["id"].asString()).isEqualTo(operator.id.toString())
        assertThat(payload["target"]["type"].asString()).isEqualTo("POST")
        assertThat(payload["details"]["actionId"].asString()).isEqualTo(body["id"].asString())
        assertThat(payload["details"]["subjectProfileId"].asString()).isEqualTo(f.owner.profileId.toString())
    }

    @Test
    @DisplayName("대표 리뷰를 제한하면 리뷰 작성자가 조치 대상 프로필이고, 감사 대상 종류는 대표 리뷰다")
    fun restrictsRepresentativeReview() {
        val f = fixture()
        val review = runBlocking { content.createReview(f.owner, content.createPlace(), BigDecimal("4.5")) }
        val reportId = report(f, "REPRESENTATIVE_REVIEW", review)

        val body = restrict("review", review, reportIds = listOf(reportId)).body(201)

        assertThat(body["targetType"].asString()).isEqualTo("review")
        assertThat(ids(body["reportIds"])).containsExactly(reportId.toString())
        val event = runBlocking { admins.auditEventsFor(review) }.single()
        val payload = jsonMapper.readTree(event.payload)
        assertThat(payload["target"]["type"].asString()).isEqualTo("REPRESENTATIVE_REVIEW")
        assertThat(payload["details"]["subjectProfileId"].asString()).isEqualTo(f.owner.profileId.toString())
    }

    @Test
    @DisplayName("해제하면 201이고 원래 제한에 종료 시각과 종료 후 90일 보관 기한을 기록하며, 해제 기록도 같은 기한이다")
    fun releasesRestriction() {
        val f = fixture()
        val restriction = restrict("post", f.postId).body(201)
        val restrictionId = UUID.fromString(restriction["id"].asString())

        val body = release("post", f.postId, restrictionId).body(201)

        assertThat(body["actionType"].asString()).isEqualTo("releaseVisibility")
        assertThat(body["active"].asBoolean()).isFalse()
        assertThat(body["reversesActionId"].asString()).isEqualTo(restrictionId.toString())
        assertThat(body["endedAt"].isNull).isTrue()
        val original = history("post", f.postId).toList().single { it["id"].asString() == restrictionId.toString() }
        val endedAt = Instant.parse(original["endedAt"].asString())
        assertThat(original["active"].asBoolean()).isFalse()
        assertThat(Instant.parse(original["retainUntil"].asString())).isEqualTo(endedAt.plus(Duration.ofDays(90)))
        assertThat(body["retainUntil"].asString()).isEqualTo(original["retainUntil"].asString())
        assertThat(Instant.parse(body["createdAt"].asString())).isEqualTo(endedAt)
        val events = runBlocking { admins.auditEventsFor(f.postId) }
        assertThat(events.map { it.type }).containsExactly("MODERATION_VISIBILITY_RESTRICTED", "MODERATION_VISIBILITY_RELEASED")
        val details = jsonMapper.readTree(events.last().payload)["details"]
        assertThat(details["actionId"].asString()).isEqualTo(body["id"].asString())
        assertThat(details["reversesActionId"].asString()).isEqualTo(restrictionId.toString())
        assertThat(details["subjectProfileId"].asString()).isEqualTo(f.owner.profileId.toString())
        // 연결한 신고가 없어도 키를 빼지 않고 빈 배열이다.
        assertThat(details["reportIds"].isArray).isTrue()
        assertThat(details["reportIds"].size()).isZero()
    }

    @Test
    @DisplayName("이미 제한 중, 삭제됐거나 없는 대상의 제한, 이미 끝난 제한의 해제는 409 MODERATION_CONFLICT다")
    fun conflicts() {
        val f = fixture()
        val restriction = UUID.fromString(restrict("post", f.postId).body(201)["id"].asString())
        val place = runBlocking { content.createPlace() }
        val deletedPost = runBlocking { content.createPost(f.owner, place).also { content.deletePost(it) } }
        val deletedReview = runBlocking { content.createReview(f.owner, place, BigDecimal("4.0")).also { content.deleteReview(it) } }
        val deletedProfile = runBlocking { content.createMember().also { content.deleteProfile(it.profileId) } }
        release("post", f.postId, restriction).expectStatus().isCreated

        val codes =
            listOf(
                restrict("post", f.postId).also { it.expectStatus().isCreated }.let { restrict("post", f.postId) },
                restrict("post", deletedPost),
                restrict("review", deletedReview),
                restrict("profile", deletedProfile.profileId),
                restrict("post", UUID.randomUUID()),
                release("post", f.postId, restriction),
            ).map { it.body(409)["code"].asString() }

        assertThat(codes).containsOnly("MODERATION_CONFLICT")
    }

    @Test
    @DisplayName("해제할 제한 ID가 다른 대상의 것이거나 제한이 아니면 400 MODERATION_INVALID·reversesActionId NOT_FOUND다")
    fun rejectsMismatchedReversal() {
        val f = fixture()
        val otherPost = runBlocking { content.createPost(f.owner, content.createPlace()) }
        val otherRestriction = UUID.fromString(restrict("post", otherPost).body(201)["id"].asString())
        val own = UUID.fromString(restrict("post", f.postId).body(201)["id"].asString())
        val releaseRow = UUID.fromString(release("post", f.postId, own).body(201)["id"].asString())
        restrict("post", f.postId).expectStatus().isCreated

        listOf(otherRestriction, releaseRow, UUID.randomUUID()).forEach { id ->
            val body = release("post", f.postId, id).body(400)
            assertThat(body["code"].asString()).isEqualTo("MODERATION_INVALID")
            assertThat(body.fieldErrors()).containsExactly("reversesActionId:NOT_FOUND")
        }
    }

    @Test
    @DisplayName("판단 근거가 정리 후 비면 REQUIRED, 1,000 코드 포인트를 넘으면 TOO_LONG, 저장할 수 없는 문자가 있으면 INVALID_FORMAT이다")
    fun validatesReason() {
        val f = fixture()

        assertThat(restrict("post", f.postId, reason = "   ").body(400).fieldErrors()).containsExactly("reason:REQUIRED")
        assertThat(restrict("post", f.postId, reason = "가".repeat(1001)).body(400).fieldErrors()).containsExactly("reason:TOO_LONG")
        val unstorable = restrict("post", f.postId, reason = "근거\u0000").body(400)
        assertThat(unstorable["code"].asString()).isEqualTo("MODERATION_INVALID")
        assertThat(unstorable.fieldErrors()).containsExactly("reason:INVALID_FORMAT")
        assertThat(restrict("post", f.postId, reason = "😀".repeat(1000)).body(201)["reason"].asString()).hasSize(2000)
    }

    @Test
    @DisplayName("보관이 끝났거나 다른 대상의 신고, 없는 신고는 NOT_LINKABLE이고, 프로필 조치에는 그 프로필이 쓴 콘텐츠의 신고도 연결한다")
    fun validatesReportLinks() {
        val f = fixture()
        val expired = report(f, "POST", f.postId, createdAt = Instant.now().minus(Duration.ofDays(100)))
        val otherPost = runBlocking { content.createPost(f.owner, content.createPlace()) }
        val otherReport = report(f, "POST", otherPost)

        listOf(listOf(expired), listOf(otherReport), listOf(UUID.randomUUID())).forEach { reportIds ->
            val body = restrict("post", f.postId, reportIds = reportIds).body(400)
            assertThat(body["code"].asString()).isEqualTo("MODERATION_INVALID")
            assertThat(body.fieldErrors()).containsExactly("reportIds:NOT_LINKABLE")
        }

        val profileReport = report(f, "PROFILE", f.owner.profileId)
        // 같은 신고자는 같은 대상 버전을 한 번만 신고할 수 있다(reports 고유 제약). 다른 신고자로 신고한다.
        val postReport = report(f, "POST", f.postId, reporter = runBlocking { content.createMember() })
        val body = restrict("profile", f.owner.profileId, reportIds = listOf(profileReport, postReport)).body(201)
        assertThat(ids(body["reportIds"])).containsExactlyInAnyOrder(profileReport.toString(), postReport.toString())
        val event = runBlocking { admins.auditEventsFor(f.owner.profileId) }.single()
        assertThat(jsonMapper.readTree(event.payload)["target"]["type"].asString()).isEqualTo("PROFILE")
        // 다른 사람의 프로필 조치에는 연결할 수 없다.
        val stranger = runBlocking { content.createMember() }
        assertThat(restrict("profile", stranger.profileId, reportIds = listOf(postReport)).body(400).fieldErrors())
            .containsExactly("reportIds:NOT_LINKABLE")
    }

    private fun validBody(postId: UUID): Map<String, Any?> =
        mapOf("targetType" to "post", "targetId" to postId.toString(), "actionType" to "restrictVisibility", "reason" to "근거")

    @Test
    @DisplayName("필수 입력 누락, null, 타입·UUID 형식 오류는 400 VALIDATION_FAILED이고 fieldErrors가 없다")
    fun rejectsMalformedRequests() {
        val f = fixture()
        val valid = validBody(f.postId)
        val release = valid + ("actionType" to "releaseVisibility")
        val required = valid.keys.flatMap { listOf(valid - it, valid + (it to null), valid + (it to 1)) }
        val optional =
            listOf(
                valid + ("targetId" to "not-a-uuid"),
                valid + ("targetId" to "1-1-1-1-1"),
                valid + ("reportIds" to null),
                valid + ("reportIds" to "x"),
                valid + ("reportIds" to listOf("x")),
                valid + ("reportIds" to listOf(1)),
                valid + ("reversesActionId" to null),
                valid + ("reversesActionId" to "x"),
                release + ("reversesActionId" to null),
                release + ("reversesActionId" to "x"),
                release + ("reversesActionId" to 1),
                // 값 오류가 함께 있어도 형식 오류만 보낸다.
                valid + mapOf("targetType" to "comment", "reason" to null),
                valid + mapOf("actionType" to "delete", "reversesActionId" to null),
            )

        (required + optional + listOf(emptyMap())).forEach { body ->
            val error = record(body).body(400)
            assertThat(error["code"].asString()).`as`(body.toString()).isEqualTo("VALIDATION_FAILED")
            assertThat(error.has("fieldErrors")).`as`(body.toString()).isFalse()
        }
        assertThat(history("post", f.postId).size()).isZero()
    }

    @Test
    @DisplayName("허용하지 않는 종류는 UNSUPPORTED_VALUE, 제한에 보낸 원래 제한 ID는 NOT_ALLOWED, 해제에서 빠지면 REQUIRED다")
    fun rejectsInvalidValues() {
        val f = fixture()
        val valid = validBody(f.postId)

        fun errors(body: Map<String, Any?>) = record(body).body(400).let { listOf(it["code"].asString()) + it.fieldErrors() }

        assertThat(errors(valid + ("targetType" to "comment"))).containsExactly("MODERATION_INVALID", "targetType:UNSUPPORTED_VALUE")
        assertThat(errors(valid + ("actionType" to "delete"))).containsExactly("MODERATION_INVALID", "actionType:UNSUPPORTED_VALUE")
        assertThat(errors(valid + mapOf("targetType" to "Post", "actionType" to "")))
            .containsExactly("MODERATION_INVALID", "targetType:UNSUPPORTED_VALUE", "actionType:UNSUPPORTED_VALUE")
        assertThat(errors(valid + ("reversesActionId" to UUID.randomUUID().toString())))
            .containsExactly("MODERATION_INVALID", "reversesActionId:NOT_ALLOWED")
        assertThat(errors(valid + ("actionType" to "releaseVisibility")))
            .containsExactly("MODERATION_INVALID", "reversesActionId:REQUIRED")
        assertThat(history("post", f.postId).size()).isZero()
    }

    @Test
    @DisplayName("UUID는 대소문자를 가리지 않는다")
    fun acceptsUppercaseUuids() {
        val f = fixture()
        val reportId = report(f, "POST", f.postId)
        val body =
            mapOf(
                "targetType" to "post",
                "targetId" to f.postId.toString().uppercase(),
                "actionType" to "restrictVisibility",
                "reason" to "근거",
                "reportIds" to listOf(reportId.toString().uppercase()),
            )

        val action = record(body).body(201)

        assertThat(action["targetId"].asString()).isEqualTo(f.postId.toString())
        assertThat(ids(action["reportIds"])).containsExactly(reportId.toString())
    }

    @Test
    @DisplayName("SUPERADMIN이 아니면(OWNER만 가진 관리자 포함) 403이고, Origin이 없으면 403이다")
    fun requiresOperatePermissionAndOrigin() {
        val f = fixture()
        val noRole = admins.sessionOf(runBlocking { admins.createAdmin(activeRoles = emptySet()) }.id)
        val body = mapOf("targetType" to "post", "targetId" to f.postId, "actionType" to "restrictVisibility", "reason" to "근거")

        assertThat(record(body, token = noRole).body(403)["code"].asString()).isEqualTo("FORBIDDEN")
        val withoutOrigin = call(HttpMethod.POST, "/api/v1/moderation-actions", jsonMapper.writeValueAsString(body), origin = null)
        assertThat(withoutOrigin.body(403)["code"].asString()).isEqualTo("FORBIDDEN")
        assertThat(history("post", f.postId).size()).isZero()
    }

    @Test
    @DisplayName("같은 대상을 동시에 제한하면 하나만 201이고 나머지는 409다")
    fun concurrentRestrictionsAreSerialized() {
        val f = fixture()

        val statuses =
            runBlocking(Dispatchers.IO) {
                List(4) { async { restrict("post", f.postId).returnResult(String::class.java).status.value() } }.awaitAll()
            }

        assertThat(statuses.sorted()).containsExactly(201, 409, 409, 409)
        assertThat(history("post", f.postId).size()).isEqualTo(1)
    }

    // 동시 요청 테스트는 타이밍에 기대므로, 대상 잠금을 직접 쥐고 그사이 다른 제한이 생기게 한다. 잠근 뒤 확인하지 않으면
    // 제한 요청은 활성 제한 고유 인덱스에 걸려 서버 오류(500)가 된다.
    @Test
    @DisplayName("다른 트랜잭션이 대상 잠금을 쥔 채 제한을 만들면, 기다리던 제한 요청은 잠금 뒤 다시 확인해 409다")
    fun waitsForTargetLock() {
        val f = fixture()

        val status =
            runBlocking {
                suspendTransaction(db = database) {
                    exec("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", "moderation-target:POST:${f.postId}")
                    val request = async(Dispatchers.IO) { restrict("post", f.postId).returnResult(String::class.java).status.value() }
                    delay(1_000)
                    assertThat(request.isCompleted).`as`("잠금이 풀리기 전에 끝나면 안 된다").isFalse()
                    runBlocking { content.action("POST", f.postId, f.owner, operator.id, Instant.now().truncatedTo(ChronoUnit.MICROS)) }
                    request
                }
            }.let { runBlocking { it.await() } }

        assertThat(status).isEqualTo(409)
    }

    // 이슈 #88. 회원의 삭제는 커밋 전이라 보이지 않으므로, 기다리지 않으면 지워진 대상에 진행 중인 제한이 남는다.
    @Test
    @DisplayName("회원이 지우는 중인 글·대표 리뷰·프로필을 제한하면, 삭제가 끝나기를 기다린 뒤 409이고 제한이 남지 않는다")
    fun restrictionWaitsForDeletion() {
        val f = fixture()
        val review = runBlocking { content.createReview(f.owner, content.createPlace(), BigDecimal("4.0")) }
        val deletions =
            listOf<Triple<String, UUID, suspend MemberDeletion.() -> Unit>>(
                Triple("post", f.postId) { deletePost(f.postId) },
                Triple("review", review) { deleteReview(review) },
                Triple("profile", f.owner.profileId) { deleteProfile(f.owner.profileId) },
            )
        deletions.forEach { (type, id, delete) ->
            val status =
                raceWithMember({ restrict(type, id) }) { request ->
                    delete()
                    awaitBlockedByThisTransaction(request())
                }

            assertThat(status).`as`(type).isEqualTo(409)
            assertThat(history(type, id).size()).`as`(type).isZero()
        }
    }

    @Test
    @DisplayName("제한이 먼저면 회원의 삭제가 기다렸다가 그 제한까지 끝낸다")
    fun deletionWaitsForRestriction() {
        val f = fixture()
        val review = runBlocking { content.createReview(f.owner, content.createPlace(), BigDecimal("4.0")) }
        val deletions =
            listOf<Triple<ReportTarget, String, suspend MemberDeletion.() -> Unit>>(
                Triple(ReportTarget(ReportTargetType.POST, f.postId), "post") { deletePost(f.postId) },
                Triple(ReportTarget(ReportTargetType.REPRESENTATIVE_REVIEW, review), "review") { deleteReview(review) },
                Triple(ReportTarget(ReportTargetType.PROFILE, f.owner.profileId), "profile") { deleteProfile(f.owner.profileId) },
            )
        val actions = ModerationActionWriteAdapter()
        deletions.forEach { (target, type, delete) ->
            runBlocking {
                val deletion =
                    suspendTransaction(db = database) {
                        actions.lockTarget(target)
                        val subject = actions.lockSubjectProfileOf(target)!!
                        val deletion = this@runBlocking.async(Dispatchers.IO) { content.memberTransaction { delete() } }
                        awaitBlockedByThisTransaction(deletion)
                        actions.insertAction(restrictionOf(target, subject))
                        deletion
                    }
                deletion.await()
            }

            val restriction = history(type, target.id).single()
            assertThat(restriction["endedAt"].isNull).`as`(type).isFalse()
            assertThat(Instant.parse(restriction["retainUntil"].asString()))
                .`as`(type)
                .isEqualTo(Instant.parse(restriction["endedAt"].asString()).plus(Duration.ofDays(90)))
        }
    }

    // 회원의 프로필 삭제는 프로필 행 → 글 → 제한 행 순서로 잠근다. 관리자가 반대로 잠그면 교착이 나서 한쪽이 실패한다.
    @Test
    @DisplayName("회원이 프로필을 지우는 동안 그 글을 제한하거나 해제해도 교착 없이 삭제가 끝나고 409다")
    fun profileDeletionDoesNotDeadlock() {
        val f = fixture()
        val restricted = runBlocking { content.createPost(f.owner, content.createPlace()) }
        val restrictionId = UUID.fromString(restrict("post", restricted).body(201)["id"].asString())

        val statuses =
            listOf<Pair<UUID, () -> WebTestClient.ResponseSpec>>(
                f.postId to { restrict("post", f.postId) },
                restricted to { release("post", restricted, restrictionId) },
            ).map { (postId, call) ->
                raceWithMember(call) { request ->
                    lockProfile(f.owner.profileId)
                    awaitBlockedByThisTransaction(request())
                    deletePost(postId)
                }
            }

        assertThat(statuses).containsExactly(409, 409)
        assertThat(history("post", f.postId).size()).isZero()
        assertThat(history("post", restricted).single()["endedAt"].isNull).isFalse()
    }

    /** 회원 트랜잭션 안에서 관리자 요청을 시작하고([member]에 넘긴 함수), 회원이 커밋한 뒤의 응답 상태를 돌려준다. */
    private fun raceWithMember(
        call: () -> WebTestClient.ResponseSpec,
        member: suspend MemberDeletion.(request: () -> Deferred<Int>) -> Unit,
    ): Int =
        runBlocking {
            val request = async(Dispatchers.IO, CoroutineStart.LAZY) { call().returnResult(String::class.java).status.value() }
            content.memberTransaction { member { request.apply { start() } } }
            request.await()
        }

    private fun restrictionOf(
        target: ReportTarget,
        subject: UUID,
    ) = NewModerationAction(
        id = UUID.randomUUID(),
        target = target,
        subjectProfileId = subject,
        actionType = ModerationActionType.RESTRICT_VISIBILITY,
        reason = "판단 근거",
        actorAdminId = operator.id,
        reversesActionId = null,
        createdAt = Instant.now().truncatedTo(ChronoUnit.MICROS),
        retainUntil = null,
    )

    private fun JsonNode.single(): JsonNode = also { assertThat(it.size()).isEqualTo(1) }[0]

    @Test
    @DisplayName("근거 신고 조회에 빈 목록을 넘기면 SQL을 만들지 않고 빈 목록이다")
    fun retainedReportsWithNoIds() {
        val reports =
            runBlocking {
                suspendTransaction(db = database) { ModerationActionWriteAdapter().retainedReports(emptySet(), Instant.now()) }
            }

        assertThat(reports).isEmpty()
    }

    private suspend fun exec(
        sql: String,
        value: String,
    ) {
        TransactionManager.current().exec(sql, listOf(TextColumnType() to value))
    }

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun database(registry: DynamicPropertyRegistry) = PostgresTestDatabase.registerR2dbc(registry)
    }
}
