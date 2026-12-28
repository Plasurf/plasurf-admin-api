package com.plasurf.adminapi.place.adapter.inbound.web

import com.plasurf.adminapi.support.AdminFixtures
import com.plasurf.adminapi.support.PlaceFixtures
import com.plasurf.adminapi.support.PlaceFixtures.NewPlace
import com.plasurf.adminapi.support.PostgresTestDatabase
import com.plasurf.adminapi.support.TaxonomyFixtures
import com.plasurf.adminapi.support.awaitBlockedByThisTransaction
import com.plasurf.adminapi.taxonomy.adapter.inbound.web.TaxonomyApiClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.toList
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
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.util.UUID

// 장소 사진의 연결·순서 변경·제거. plasurf-docs design/api/admin.md "장소 등록·수정 입력과 응답",
// design/data-lifecycle.md "공용 장소 사진", design/data-model.md `place_photos`
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "plasurf.storage.media-bucket=test-media",
        "plasurf.storage.uploads-bucket=test-uploads",
        "plasurf.storage.hmac.access-id=GOOGTEST",
        "plasurf.storage.hmac.secret=test-secret",
    ],
)
class PlacePhotoEditingApiTest {
    @LocalServerPort
    private var port: Int = 0

    @Autowired
    private lateinit var jsonMapper: JsonMapper

    private val admins by lazy { AdminFixtures() }
    private val places by lazy { PlaceFixtures() }
    private val taxonomy by lazy { TaxonomyFixtures() }
    private val api by lazy { TaxonomyApiClient(port, jsonMapper) }
    private val admin by lazy { runBlocking { admins.createAdmin() } }
    private val token by lazy { admins.sessionOf(admin.id) }

    private fun sql(statement: String) = runBlocking { suspendTransaction(db = PostgresTestDatabase.owner) { exec(statement) } }

    /** 한 열짜리 조회의 결과. */
    private fun rows(query: String): List<String> =
        runBlocking {
            suspendTransaction(db = PostgresTestDatabase.owner) {
                exec(query, explicitStatementType = StatementType.SELECT) { it.get(0, String::class.java)!! }!!.toList().filterNotNull()
            }
        }

    private fun upload(
        status: String = "READY",
        owner: UUID = admin.id,
        expires: String = "1 hour",
    ): String {
        val id = UUID.randomUUID()
        val error = if (status == "FAILED") "'TOO_LARGE'" else "NULL"
        sql(
            "INSERT INTO place_photo_uploads (id, created_by_admin_id, status, display_storage_key, error_code, upload_expires_at, " +
                "unattached_expires_at, created_at) VALUES ('$id', '$owner', '$status', 'places/$id.webp', $error, now(), " +
                "now() + interval '$expires', now())",
        )
        return id.toString()
    }

    private fun place() = runBlocking { places.create(NewPlace("장소")) }.toString()

    private fun body(
        version: String,
        photos: String,
        fields: String = "",
    ) = """{"expectedVersion":"$version","photos":[$photos]$fields}"""

    private fun patch(
        id: String,
        body: String,
    ) = api.success(200, HttpMethod.PATCH, "/api/v1/places/$id", token, body)

    private fun patchError(
        status: Int,
        code: String,
        id: String,
        body: String,
    ) = api.error(status, code, HttpMethod.PATCH, "/api/v1/places/$id", token, body)

    private fun new(uploadId: String) = """{"uploadId":"$uploadId"}"""

    private fun kept(photoId: String) = """{"photoId":"$photoId"}"""

    private fun JsonNode.photoIds() = this["place"]["photos"].toList().map { it["id"].asString() }

    private fun JsonNode.version() = this["version"].asString()

    private fun storedPhotos(placeId: String) =
        rows("SELECT concat_ws(',', position, storage_key, source) FROM place_photos WHERE place_id = '$placeId' ORDER BY position")

    private fun deletionJobs(uploadId: String) =
        rows(
            "SELECT concat_ws(',', bucket_code, status, attempt_count, coalesce(owner_profile_id::text, 'none')) " +
                "FROM media_deletion_jobs WHERE object_key = 'places/$uploadId.webp'",
        )

    @Test
    @DisplayName("등록하면서 올린 사진을 보낸 순서대로 연결하고, 출처를 정리해 저장하며, 업로드를 소비한다")
    fun attachesOnCreate() {
        val category =
            "p" +
                UUID
                    .randomUUID()
                    .toString()
                    .replace("-", "")
                    .take(20)
        runBlocking { taxonomy.createCategory(code = category) }
        val (first, second) = listOf(upload(), upload())

        val created =
            api.success(
                201,
                HttpMethod.POST,
                "/api/v1/places",
                token,
                """{"name":"장소","position":{"latitude":37.5,"longitude":127},"categoryCodes":["$category"],
                    "primaryCategoryCode":"$category",
                    "photos":[{"uploadId":"$first","source":" 운영자 촬영 "},{"uploadId":"$second","source":"  "}]}""",
            )

        val place = created["place"]
        assertThat(created.version()).isEqualTo("1")
        assertThat(storedPhotos(place["id"].asString()))
            .containsExactly("1,places/$first.webp,운영자 촬영", "2,places/$second.webp")
        assertThat(place["photos"][0]["source"].asString()).isEqualTo("운영자 촬영")
        assertThat(place["photos"][1]["source"].isNull).isTrue()
        assertThat(place["photo"]["url"].asString()).startsWith("https://storage.googleapis.com/test-media/places/$first.webp?")
        assertThat(rows("SELECT concat_ws(',', status, display_storage_key) FROM place_photo_uploads WHERE id IN ('$first', '$second')"))
            .containsExactly("ATTACHED", "ATTACHED")
        val status = api.success(200, HttpMethod.GET, "/api/v1/place-photo-uploads/$first", token)
        assertThat(status["status"].asString()).isEqualTo("attached")
        assertThat(deletionJobs(first)).isEmpty()
    }

    @Test
    @DisplayName("사진을 추가하고 순서를 맞바꾸고 빼면 남은 사진의 ID를 유지하고, 빠진 사진의 파일만 media 버킷의 삭제 작업에 등록한다")
    fun replacesPhotos() {
        val id = place()
        val (a, b, c) = listOf(upload(), upload(), upload())
        val (photoA, photoB) = patch(id, body("1", "${new(a)},${new(b)}")).photoIds()

        val swapped = patch(id, body("2", "${kept(photoB)},${kept(photoA)}"))
        assertThat(swapped.photoIds()).containsExactly(photoB, photoA)
        assertThat(swapped.version()).isEqualTo("3")
        assertThat(listOf(a, b).flatMap(::deletionJobs)).isEmpty()

        val replaced = patch(id, body("3", "${new(c)},${kept(photoA)}", ""","description":"새 소개""""))
        assertThat(replaced.version()).isEqualTo("4")
        assertThat(replaced["place"]["description"].asString()).isEqualTo("새 소개")
        assertThat(replaced.photoIds()[1]).isEqualTo(photoA)
        assertThat(storedPhotos(id)).containsExactly("1,places/$c.webp", "2,places/$a.webp")
        assertThat(deletionJobs(b)).containsExactly("media,QUEUED,0,none")

        val current = replaced.photoIds()
        assertThat(patch(id, body("4", current.joinToString(",") { kept(it) })).version()).isEqualTo("4")
        assertThat(patch(id, """{"expectedVersion":"4","description":"또 소개"}""").photoIds()).isEqualTo(current)

        assertThat(patch(id, body("5", "")).photoIds()).isEmpty()
        assertThat(listOf(a, b, c).map { deletionJobs(it).size }).containsExactly(1, 1, 1)
    }

    @Test
    @DisplayName("준비되지 않았거나 실패·소비·만료됐거나 다른 관리자가 올렸거나 없는 업로드는 409이고, 함께 보낸 변경도 저장하지 않는다")
    fun rejectsUnavailableUploads() {
        val id = place()
        val usable = upload()
        val other = runBlocking { admins.createAdmin() }

        listOf(
            upload("PENDING"),
            upload("FAILED"),
            upload("ATTACHED"),
            upload("DELETING"),
            upload(expires = "-1 second"),
            upload(owner = other.id),
            UUID.randomUUID().toString(),
        ).forEach {
            patchError(409, "PLACE_PHOTO_UPLOAD_UNAVAILABLE", id, body("1", "${new(usable)},${new(it)}", ""","name":"새 이름""""))
        }

        val stored = api.success(200, HttpMethod.GET, "/api/v1/places/$id", token)
        assertThat(stored.version()).isEqualTo("1")
        assertThat(stored["place"]["name"].asString()).isEqualTo("장소")
        assertThat(stored.photoIds()).isEmpty()
        assertThat(patch(id, body("1", new(usable))).photoIds()).hasSize(1)
    }

    @Test
    @DisplayName("다른 장소의 사진은 UNKNOWN_PHOTO, 출처만 다른 같은 업로드는 DUPLICATE이고, 버전이 다르면 충돌을 먼저 알린다")
    fun rejectsInvalidPhotos() {
        val id = place()
        val foreign = patch(place(), body("1", new(upload()))).photoIds().single()
        val uploadId = upload()

        assertThat(api.fieldErrors(patchError(400, "PLACE_INVALID", id, body("1", kept(foreign))))).containsExactly("photos:UNKNOWN_PHOTO")
        val twice = """${new(uploadId)},{"uploadId":"$uploadId","source":"다른 출처"}"""
        assertThat(api.fieldErrors(patchError(400, "PLACE_INVALID", id, body("1", twice)))).containsExactly("photos:DUPLICATE")
        patchError(409, "PLACE_VERSION_CONFLICT", id, body("9", kept(foreign)))
    }

    @Test
    @DisplayName("다른 요청이 소비 중인 업로드를 연결하면 끝나기를 기다린 뒤 409로 답해, 한 업로드가 두 번 연결되지 않는다")
    fun waitsForConcurrentConsumption() {
        val id = place()
        val uploadId = upload()
        val sessionToken = token

        val status =
            runBlocking {
                suspendTransaction(db = PostgresTestDatabase.owner) {
                    exec("UPDATE place_photo_uploads SET status = 'ATTACHED', display_storage_key = NULL WHERE id = '$uploadId'")
                    val linking =
                        this@runBlocking.async(Dispatchers.IO) {
                            api
                                .call(HttpMethod.PATCH, "/api/v1/places/$id", sessionToken, body("1", new(uploadId)))
                                .expectBody()
                                .returnResult()
                                .status
                                .value()
                        }
                    awaitBlockedByThisTransaction(linking)
                    linking
                }.await()
            }

        assertThat(status).isEqualTo(409)
        assertThat(storedPhotos(id)).isEmpty()
    }

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun database(registry: DynamicPropertyRegistry) = PostgresTestDatabase.registerR2dbc(registry)
    }
}
