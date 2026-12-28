package com.plasurf.adminapi.place.adapter.inbound.web

import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.support.AdminFixtures
import com.plasurf.adminapi.support.PostgresTestDatabase
import com.plasurf.adminapi.taxonomy.adapter.inbound.web.TaxonomyApiClient
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.statements.StatementType
import org.jetbrains.exposed.v1.r2dbc.transactions.suspendTransaction
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.http.HttpMethod
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import tools.jackson.databind.json.JsonMapper
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

// plasurf-docs design/api/admin.md "공용 장소 사진 업로드 주소 발급", "공용 장소 사진 처리 상태 조회",
// design/api/README.md "이미지 업로드 공통 규약"
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "plasurf.storage.media-bucket=test-media",
        "plasurf.storage.uploads-bucket=test-uploads",
        "plasurf.storage.hmac.access-id=GOOGTEST",
        "plasurf.storage.hmac.secret=test-secret",
    ],
)
class PlacePhotoUploadApiTest {
    @LocalServerPort
    private var port: Int = 0

    @Autowired
    private lateinit var jsonMapper: JsonMapper

    private val admins by lazy { AdminFixtures() }
    private val api by lazy { TaxonomyApiClient(port, jsonMapper) }
    private val admin by lazy { runBlocking { admins.createAdmin() } }
    private val token by lazy { admins.sessionOf(admin.id) }

    private fun tokenOf(vararg roles: AdminRole) = admins.sessionOf(runBlocking { admins.createAdmin(activeRoles = roles.toSet()) }.id)

    private fun issue(body: String = """{"contentType":"image/png","sizeBytes":20971520}""") =
        api.success(201, HttpMethod.POST, PATH, token, body)

    private fun statusOf(uploadId: String) = api.success(200, HttpMethod.GET, "$PATH/$uploadId", token)

    private fun sql(statement: String) = runBlocking { suspendTransaction(db = PostgresTestDatabase.owner) { exec(statement) } }

    @Test
    @DisplayName("업로드 주소와 헤더를 발급하고, 같은 ID의 원본·표시용 키와 만료 시각을 PENDING 행으로 저장한다")
    fun issuesUpload() {
        val before = Instant.now().truncatedTo(ChronoUnit.SECONDS)
        val issued = issue()
        val after = Instant.now()

        val id = issued["uploadId"].asString()
        assertThat(issued.propertyNames().asSequence().toSet()).containsExactlyInAnyOrder("uploadId", "status", "upload")
        assertThat(issued["status"].asString()).isEqualTo("pending")
        val upload = issued["upload"]
        assertThat(upload.propertyNames().asSequence().toSet()).containsExactlyInAnyOrder("method", "url", "headers", "expiresAt")
        assertThat(upload["method"].asString()).isEqualTo("PUT")
        assertThat(upload["url"].asString()).startsWith("https://storage.googleapis.com/test-uploads/places/$id?")
        assertThat(upload["headers"].toString()).isEqualTo("""{"Content-Type":"image/png","x-goog-content-length-range":"1,20971520"}""")
        val expiresAt = Instant.parse(upload["expiresAt"].asString())
        assertThat(expiresAt.minus(Duration.ofMinutes(10))).isBetween(before, after)

        val row =
            runBlocking {
                suspendTransaction(db = PostgresTestDatabase.owner) {
                    exec(
                        "SELECT concat_ws(',', created_by_admin_id, status, source_storage_key, display_storage_key, " +
                            "extract(epoch FROM upload_expires_at)::bigint) FROM place_photo_uploads WHERE id = '$id'",
                        explicitStatementType = StatementType.SELECT,
                    ) { it.get(0, String::class.java)!! }!!.single()
                }
            }
        assertThat(row).isEqualTo("${admin.id},PENDING,places/$id,places/$id.webp,${expiresAt.epochSecond}")
        assertThat(statusOf(id).toString()).isEqualTo("""{"uploadId":"$id","status":"pending","errorCode":null,"previewUrl":null}""")
    }

    @Test
    @DisplayName("필드가 없거나 타입이 다르거나 크기가 양의 정수가 아니면 VALIDATION_FAILED, 받지 않는 형식과 20MiB 초과는 IMAGE_INVALID다")
    fun rejectsInvalidRequests() {
        listOf(
            "{}",
            """{"contentType":"image/png"}""",
            """{"contentType":null,"sizeBytes":1}""",
            """{"contentType":"image/png","sizeBytes":0}""",
            """{"contentType":"image/png","sizeBytes":"1"}""",
            """{"contentType":"image/png","sizeBytes":1.5}""",
            """{"contentType":"image/gif","sizeBytes":-1}""",
        ).forEach {
            assertThat(api.fieldErrors(api.error(400, "VALIDATION_FAILED", HttpMethod.POST, PATH, token, it))).`as`(it).isEmpty()
        }
        mapOf(
            """{"contentType":"image/gif","sizeBytes":1}""" to listOf("contentType:UNSUPPORTED_TYPE"),
            """{"contentType":"image/jpeg","sizeBytes":20971521}""" to listOf("sizeBytes:TOO_LARGE"),
            """{"contentType":"image/heic","sizeBytes":99999999999999999999}""" to
                listOf("contentType:UNSUPPORTED_TYPE", "sizeBytes:TOO_LARGE"),
        ).forEach { (body, expected) ->
            assertThat(api.fieldErrors(api.error(400, "IMAGE_INVALID", HttpMethod.POST, PATH, token, body)))
                .`as`(body)
                .containsExactlyElementsOf(expected)
        }
        listOf("image/jpeg", "image/webp").forEach { issue("""{"contentType":"$it","sizeBytes":1}""") }
    }

    @Test
    @DisplayName("준비된 사진만 미리보기 URL을, 실패한 사진만 오류 코드를 돌려주고, 미첨부 기한이 지나면 deleting이다")
    fun reportsStatus() {
        val id = issue()["uploadId"].asString()
        val update = "UPDATE place_photo_uploads SET"

        sql("$update status = 'READY', unattached_expires_at = now() + interval '1 hour' WHERE id = '$id'")
        val ready = statusOf(id)
        assertThat(ready["status"].asString()).isEqualTo("ready")
        assertThat(ready["errorCode"].isNull).isTrue()
        assertThat(ready["previewUrl"].asString())
            .startsWith("https://storage.googleapis.com/test-media/places/$id.webp?")
            .contains("&X-Goog-Expires=300&")

        sql("$update unattached_expires_at = now() - interval '1 second' WHERE id = '$id'")
        assertThat(statusOf(id).toString()).isEqualTo("""{"uploadId":"$id","status":"deleting","errorCode":null,"previewUrl":null}""")

        sql("$update status = 'ATTACHED', display_storage_key = NULL WHERE id = '$id'")
        assertThat(statusOf(id).toString()).isEqualTo("""{"uploadId":"$id","status":"attached","errorCode":null,"previewUrl":null}""")

        sql("$update status = 'FAILED', error_code = 'TOO_LARGE' WHERE id = '$id'")
        assertThat(statusOf(id).toString()).isEqualTo("""{"uploadId":"$id","status":"failed","errorCode":"TOO_LARGE","previewUrl":null}""")
    }

    @Test
    @DisplayName("SUPERADMIN이 아니면 403이고, 없거나 다른 관리자가 시작한 업로드는 404다")
    fun checksPermissionAndOwner() {
        val id = issue()["uploadId"].asString()
        val noRole = tokenOf()

        api.error(403, "FORBIDDEN", HttpMethod.POST, PATH, noRole, """{"contentType":"image/png","sizeBytes":1}""")
        api.error(403, "FORBIDDEN", HttpMethod.GET, "$PATH/$id", noRole)
        api.error(404, "NOT_FOUND", HttpMethod.GET, "$PATH/$id", tokenOf(AdminRole.SUPERADMIN))
        api.error(404, "NOT_FOUND", HttpMethod.GET, "$PATH/${UUID.randomUUID()}", token)
    }

    @Test
    @DisplayName("Origin이 없거나 허용 출처와 다르면 SUPERADMIN이어도 403이고 업로드를 만들지 않는다")
    fun rejectsForeignOrigin() {
        val uploader = runBlocking { admins.createAdmin() }
        val body = """{"contentType":"image/png","sizeBytes":1}"""

        listOf(null, "https://evil.example").forEach {
            api
                .call(HttpMethod.POST, PATH, admins.sessionOf(uploader.id), body, origin = it)
                .expectStatus()
                .isForbidden
        }

        val count =
            runBlocking {
                suspendTransaction(db = PostgresTestDatabase.owner) {
                    exec(
                        "SELECT count(*)::text FROM place_photo_uploads WHERE created_by_admin_id = '${uploader.id}'",
                        explicitStatementType = StatementType.SELECT,
                    ) { it.get(0, String::class.java)!! }!!.single()
                }
            }
        assertThat(count).isEqualTo("0")
    }

    companion object {
        private const val PATH = "/api/v1/place-photo-uploads"

        @JvmStatic
        @DynamicPropertySource
        fun database(registry: DynamicPropertyRegistry) = PostgresTestDatabase.registerR2dbc(registry)
    }
}
