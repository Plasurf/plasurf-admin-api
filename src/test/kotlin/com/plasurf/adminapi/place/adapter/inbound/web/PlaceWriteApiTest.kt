package com.plasurf.adminapi.place.adapter.inbound.web

import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.support.AdminFixtures
import com.plasurf.adminapi.support.PlaceFixtures
import com.plasurf.adminapi.support.PlaceFixtures.NewPlace
import com.plasurf.adminapi.support.PostgresTestDatabase
import com.plasurf.adminapi.support.TaxonomyFixtures
import com.plasurf.adminapi.support.TaxonomyFixtures.Companion.uniqueCode
import com.plasurf.adminapi.support.awaitBlockedByThisTransaction
import com.plasurf.adminapi.taxonomy.adapter.inbound.web.TaxonomyApiClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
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
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.text.Normalizer
import java.time.Instant
import java.util.UUID

// 장소 등록과 수정을 실제 PostgreSQL(plasurf-infra 마이그레이션 적용)로 확인한다.
// plasurf-docs design/api/admin.md "공용 장소 등록", "공용 장소 수정", "장소 등록·수정 입력과 응답", design/data-model.md places
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PlaceWriteApiTest {
    @LocalServerPort
    private var port: Int = 0

    @Autowired
    private lateinit var jsonMapper: JsonMapper

    private val admins by lazy { AdminFixtures() }
    private val taxonomy by lazy { TaxonomyFixtures() }
    private val places by lazy { PlaceFixtures() }
    private val api by lazy { TaxonomyApiClient(port, jsonMapper) }
    private val token by lazy { tokenOf(AdminRole.SUPERADMIN) }
    private val category = uniqueCode()

    private fun tokenOf(vararg roles: AdminRole) = admins.sessionOf(runBlocking { admins.createAdmin(activeRoles = roles.toSet()) }.id)

    private fun category(
        code: String = uniqueCode(),
        active: Boolean = true,
    ) = code.also { runBlocking { taxonomy.createCategory(code = it, active = active) } }

    private fun label() = uniqueCode().also { runBlocking { taxonomy.createLabel(code = it) } }

    private fun required(name: String = "장소") =
        """"name":"$name","position":{"latitude":37.5,"longitude":127.0},"categoryCodes":["$category"],"primaryCategoryCode":"$category""""

    private fun create(body: String) = api.success(201, HttpMethod.POST, "/api/v1/places", token, body)

    private fun createError(body: String) = api.error(400, "PLACE_INVALID", HttpMethod.POST, "/api/v1/places", token, body)

    private fun patch(
        id: String,
        version: String,
        fields: String,
    ) = api.success(200, HttpMethod.PATCH, "/api/v1/places/$id", token, body(version, fields))

    private fun patchError(
        status: Int,
        code: String,
        id: String,
        version: String,
        fields: String,
    ) = api.error(status, code, HttpMethod.PATCH, "/api/v1/places/$id", token, body(version, fields))

    private fun body(
        version: String,
        fields: String,
    ) = """{"expectedVersion":"$version"${if (fields.isEmpty()) "" else ",$fields"}}"""

    private fun get(id: String) = api.success(200, HttpMethod.GET, "/api/v1/places/$id", token)

    private fun JsonNode.id() = this["place"]["id"].asString()

    private fun JsonNode.codes(field: String) = this["place"][field].toList().map { it["code"].asString() }

    private fun regionColumns(id: String): String =
        runBlocking {
            suspendTransaction(db = PostgresTestDatabase.owner) {
                exec(
                    "SELECT concat_ws(',', sido, sigungu, sigungu_code, eupmyeondong, legal_dong_code) FROM places WHERE id = '$id'",
                    explicitStatementType = StatementType.SELECT,
                ) { it.get(0, String::class.java)!! }!!.single()!!
            }
        }

    @Test
    @DisplayName("필수 값만으로 등록하면 버전 1의 영업 중 장소가 되고, 나머지는 비어 있으며 조회 결과와 같다")
    fun createsWithRequiredFields() {
        category(category)

        val created = create("{${required()}}")

        assertThat(created["version"].asString()).isEqualTo("1")
        assertThat(created["place"]["businessStatus"].asString()).isEqualTo("operating")
        assertThat(created["place"]["primaryCategory"]["code"].asString()).isEqualTo(category)
        listOf("businessStatusSource", "businessStatusVerifiedAt", "openedOn", "openingSource").forEach {
            assertThat(created[it].isNull).`as`(it).isTrue()
        }
        listOf("description", "roadAddress", "lotAddress", "locationDetail", "region", "photo").forEach {
            assertThat(created["place"][it].isNull).`as`(it).isTrue()
        }
        assertThat(created).isEqualTo(get(created.id()))
    }

    @Test
    @DisplayName("모든 값을 저장하고, 텍스트는 앞뒤 공백 제거와 NFC로, 주소는 연속 공백까지 한 칸으로 정리한다")
    fun createsWithAllFields() {
        category(category)
        val other = category()
        val labels = listOf(label(), label()).sorted()
        val decomposed = Normalizer.normalize("카페", Normalizer.Form.NFD)

        val created =
            create(
                """{"name":"  $decomposed ","description":" 첫 줄\n둘째  줄 ","position":{"latitude":33,"longitude":126.5},
                "categoryCodes":["$other","$category"],"primaryCategoryCode":"$category","labelCodes":["${labels[1]}","${labels[0]}"],
                "roadAddress":" 서울\t  중구\u3000세종대로 ","lotAddress":"  ","locationDetail":"2층","businessStatus":"closed",
                "businessStatusSource":" 현장 ","businessStatusVerifiedAt":"2026-01-02T12:00:00+09:00","openedOn":"2020-02-29",
                "openingSource":"간판","photos":[]}""",
            )

        val place = created["place"]
        assertThat(place["name"].asString()).isEqualTo("카페")
        assertThat(place["description"].asString()).isEqualTo("첫 줄\n둘째  줄")
        assertThat(place["position"].toString()).isEqualTo("""{"latitude":33.0,"longitude":126.5}""")
        assertThat(place["roadAddress"].asString()).isEqualTo("서울 중구 세종대로")
        assertThat(place["lotAddress"].isNull).isTrue()
        assertThat(place["locationDetail"].asString()).isEqualTo("2층")
        assertThat(created.codes("categories")).containsExactlyInAnyOrder(category, other)
        assertThat(created.codes("labels")).containsExactlyElementsOf(labels)
        assertThat(place["businessStatus"].asString()).isEqualTo("closed")
        assertThat(created["businessStatusSource"].asString()).isEqualTo("현장")
        assertThat(created["businessStatusVerifiedAt"].asString()).isEqualTo("2026-01-02T03:00:00Z")
        assertThat(created["openedOn"].asString()).isEqualTo("2020-02-29")
        assertThat(created["openingSource"].asString()).isEqualTo("간판")
    }

    @Test
    @DisplayName("값이 규칙을 어기면 400 PLACE_INVALID와 필드별 코드다")
    fun rejectsInvalidValues() {
        category(category)
        val inactive = category(active = false)
        val nul = "\\u0000"
        val base = required()

        fun without(field: String) = base.split(Regex(""",(?=")""")).filterNot { it.startsWith("\"$field\"") }.joinToString(",")
        val cases =
            listOf(
                "${without("name")},\"name\":\"  \"" to "name:REQUIRED",
                "${without("name")},\"name\":\"${"가".repeat(101)}\"" to "name:TOO_LONG",
                "${without("name")},\"name\":\"a$nul\"" to "name:INVALID_FORMAT",
                "$base,\"description\":\"${"가".repeat(501)}\"" to "description:TOO_LONG",
                "$base,\"description\":\"$nul\"" to "description:INVALID_FORMAT",
                "$base,\"roadAddress\":\"$nul\"" to "roadAddress:INVALID_FORMAT",
                "$base,\"lotAddress\":\"\\ud800\"" to "lotAddress:INVALID_FORMAT",
                "$base,\"locationDetail\":\"${"가".repeat(101)}\"" to "locationDetail:TOO_LONG",
                "$base,\"locationDetail\":\"$nul\"" to "locationDetail:INVALID_FORMAT",
                "$base,\"businessStatusSource\":\"$nul\"" to "businessStatusSource:INVALID_FORMAT",
                "$base,\"businessStatusSource\":\" \"" to "businessStatusSource:REQUIRED",
                "$base,\"businessStatus\":\"OPERATING\"" to "businessStatus:UNSUPPORTED_VALUE",
                "$base,\"openingSource\":\"$nul\"" to "openingSource:INVALID_FORMAT",
                "$base,\"openedOn\":\"2999-01-01\",\"openingSource\":\"간판\"" to "openedOn:UNSUPPORTED_VALUE",
                "$base,\"labelCodes\":[\"Bad\"]" to "labelCodes:UNSUPPORTED_VALUE",
                "$base,\"labelCodes\":[\"${uniqueCode()}\"]" to "labelCodes:UNSUPPORTED_VALUE",
                "$base,\"photos\":[{\"uploadId\":\"${UUID.randomUUID()}\",\"source\":\"$nul\"}]" to "photos:INVALID_FORMAT",
                "$base,\"photos\":[${List(6) { "{\"uploadId\":\"${UUID.randomUUID()}\"}" }.joinToString(",")}]" to "photos:TOO_MANY",
                base.replace("37.5", "90.1") to "position:OUT_OF_RANGE",
                base.replace("[\"$category\"]", "[\"Bad\",\"$category\"]") to "categoryCodes:UNSUPPORTED_VALUE",
                "${without("primaryCategoryCode")},\"primaryCategoryCode\":\"Bad\"" to "primaryCategoryCode:UNSUPPORTED_VALUE",
                base.replace("[\"$category\"]", "[]") to "categoryCodes:REQUIRED",
                base.replace("[\"$category\"]", "[\"$category\",\"$category\"]") to "categoryCodes:DUPLICATE",
                base.replace("[\"$category\"]", "[\"$category\",\"$inactive\"]") to "categoryCodes:UNSUPPORTED_VALUE",
            )
        cases.forEach { (fields, expected) ->
            assertThat(api.fieldErrors(createError("{$fields}"))).`as`(fields.take(200)).containsExactly(expected)
        }
    }

    @Test
    @DisplayName("필수 값 누락, 허용하지 않는 null, 잘못된 타입과 날짜·시각·버전 형식은 필드 오류 없이 400 VALIDATION_FAILED다")
    fun rejectsMalformedBodies() {
        category(category)
        val base = required()
        val id = create("{$base}").id()
        val creates =
            listOf(
                "{}",
                "{${base.replace("\"name\":\"장소\"", "\"name\":null")}}",
                "{${base.replace(",\"longitude\":127.0", "")}}",
                "{${base.replace("37.5", "\"37.5\"")}}",
                "{$base,\"labelCodes\":null}",
                "{$base,\"businessStatus\":null}",
                "{$base,\"description\":1}",
                "{$base,\"businessStatusSource\":\"전화\",\"businessStatusVerifiedAt\":\"어제\"}",
                "{$base,\"businessStatusSource\":\"전화\",\"businessStatusVerifiedAt\":\"0000-12-31T23:59:59Z\"}",
                "{$base,\"openingSource\":\"간판\",\"openedOn\":\"2021-02-29\"}",
                "{$base,\"photos\":[{\"photoId\":\"${UUID.randomUUID()}\"}]}",
                "{$base,\"photos\":[{\"uploadId\":\"1\"}]}",
            )
        creates.forEach { body ->
            val error = api.error(400, "VALIDATION_FAILED", HttpMethod.POST, "/api/v1/places", token, body)
            assertThat(error.has("fieldErrors")).`as`(body).isFalse()
        }
        listOf(
            """{"name":"새 이름"}""",
            """{"expectedVersion":1}""",
            """{"expectedVersion":"01"}""",
            """{"expectedVersion":"1","position":null}""",
        ).forEach { api.error(400, "VALIDATION_FAILED", HttpMethod.PATCH, "/api/v1/places/$id", token, it) }
    }

    @Test
    @DisplayName("생략한 값은 유지하고 null은 비우며, 실제로 바뀐 수정만 버전과 수정 시각을 바꾼다")
    fun updatesOnlyGivenFields() {
        category(category)
        val created = create("""{${required()},"description":"소개","roadAddress":"도로","lotAddress":"지번","locationDetail":"1층"}""")
        val id = created.id()

        val renamed = patch(id, "1", """"name":"새 이름","description":null,"lotAddress":" """")
        assertThat(renamed["version"].asString()).isEqualTo("2")
        assertThat(Instant.parse(renamed["updatedAt"].asString())).isAfter(Instant.parse(created["updatedAt"].asString()))
        assertThat(renamed["place"]["name"].asString()).isEqualTo("새 이름")
        assertThat(renamed["place"]["description"].isNull).isTrue()
        assertThat(renamed["place"]["lotAddress"].isNull).isTrue()
        assertThat(renamed["place"]["roadAddress"].asString()).isEqualTo("도로")
        assertThat(renamed["place"]["locationDetail"].asString()).isEqualTo("1층")

        listOf("", """"name":" 새 이름 ","position":{"latitude":37.5,"longitude":127},"categoryCodes":["$category"],"photos":[]""").forEach {
            assertThat(patch(id, "2", it)).`as`(it).isEqualTo(renamed)
        }
    }

    @Test
    @DisplayName("개업일을 바꾸면서 출처를 생략하거나 출처만 null로 보내면 출처가 빠졌다고 알리고, 버전이 다르면 충돌을 먼저 알린다")
    fun requiresOpeningSourceForNewDate() {
        category(category)
        val id = create("{${required()},\"openedOn\":\"2020-02-29\",\"openingSource\":\"간판\"}").id()

        listOf(""""openedOn":"2021-03-01"""", """"openingSource":null""").forEach {
            assertThat(api.fieldErrors(patchError(400, "PLACE_INVALID", id, "1", it))).`as`(it).containsExactly("openingSource:REQUIRED")
        }
        patchError(409, "PLACE_VERSION_CONFLICT", id, "9", """"openedOn":"2021-03-01"""")

        val moved = patch(id, "1", """"openedOn":"2021-03-01","openingSource":"공식 공지"""")
        assertThat(moved["openedOn"].asString()).isEqualTo("2021-03-01")
        assertThat(moved["openingSource"].asString()).isEqualTo("공식 공지")
    }

    @Test
    @DisplayName("버전이 다르면 409 PLACE_VERSION_CONFLICT이고 아무것도 바꾸지 않으며, 같은 버전의 동시 수정은 하나만 성공한다")
    fun detectsConflicts() {
        category(category)
        val id = create("{${required()}}").id()
        val updated = patch(id, "1", """"name":"먼저"""")

        // 분류 상태처럼 저장된 값을 봐야 하는 오류보다 버전 충돌을 먼저 알린다.
        listOf(
            """"name":"나중"""",
            """"primaryCategoryCode":"${uniqueCode()}"""",
            """"businessStatus":"closed","businessStatusSource":null""",
        ).forEach {
            patchError(409, "PLACE_VERSION_CONFLICT", id, "1", it)
        }
        assertThat(get(id)).isEqualTo(updated)

        val statuses =
            runBlocking {
                List(4) { n ->
                    async(Dispatchers.IO) {
                        api
                            .call(HttpMethod.PATCH, "/api/v1/places/$id", token, body("2", """"name":"동시$n""""))
                            .expectBody()
                            .returnResult()
                            .status
                            .value()
                    }
                }.map { it.await() }
            }
        assertThat(statuses).containsExactlyInAnyOrder(200, 409, 409, 409)
        assertThat(get(id)["version"].asString()).isEqualTo("3")
    }

    @Test
    @DisplayName("좌표가 바뀌면 이전 행정구역을 비우고, 다른 값만 바꾸면 유지한다")
    fun clearsRegionWhenMoved() {
        val id = runBlocking { places.create(NewPlace("장소", sido = "서울특별시", sigungu = "중구", eupmyeondong = "명동")) }.toString()
        runBlocking {
            suspendTransaction(db = PostgresTestDatabase.owner) {
                exec("UPDATE places SET sigungu_code = '11020', legal_dong_code = '1114012700' WHERE id = '$id'")
            }
        }

        patch(id, "1", """"name":"새 이름"""")
        assertThat(regionColumns(id)).isEqualTo("서울특별시,중구,11020,명동,1114012700")

        val moved = patch(id, "2", """"position":{"latitude":37.6,"longitude":126.978}""")
        assertThat(moved["place"]["region"].isNull).isTrue()
        assertThat(regionColumns(id)).isEmpty()
    }

    @Test
    @DisplayName("카테고리·대표·레이블을 바꾸고, 이미 연결된 비활성 분류는 남기며, 대표만 바꿀 수도 있다")
    fun updatesClassification() {
        category(category)
        val inactive = uniqueCode()
        val added = category()
        val oldLabel = uniqueCode()
        val newLabel = label()
        val id =
            runBlocking {
                val placeId = places.create(NewPlace("장소"), taxonomy.createCategory())
                taxonomy.assignCategory(placeId, taxonomy.createCategory(code = inactive, active = false), primary = false)
                taxonomy.assignLabel(placeId, taxonomy.createLabel(code = oldLabel, active = false))
                placeId.toString()
            }

        val changed =
            patch(
                id,
                "1",
                """"categoryCodes":["$inactive","$added","$category"],"primaryCategoryCode":"$added","labelCodes":["$oldLabel","$newLabel"]""",
            )
        assertThat(changed.codes("categories")).containsExactlyInAnyOrder(inactive, added, category)
        assertThat(changed["place"]["primaryCategory"]["code"].asString()).isEqualTo(added)
        assertThat(changed.codes("labels")).containsExactlyInAnyOrder(oldLabel, newLabel)

        val primaryOnly = patch(id, "2", """"primaryCategoryCode":"$category"""")
        assertThat(primaryOnly["version"].asString()).isEqualTo("3")
        assertThat(primaryOnly["place"]["primaryCategory"]["code"].asString()).isEqualTo(category)
        assertThat(primaryOnly.codes("categories")).containsExactlyInAnyOrder(inactive, added, category)

        assertThat(api.fieldErrors(patchError(400, "PLACE_INVALID", id, "3", """"primaryCategoryCode":"$inactive"""")))
            .containsExactly("primaryCategoryCode:UNSUPPORTED_VALUE")
        assertThat(patch(id, "3", """"labelCodes":[]""").codes("labels")).isEmpty()
    }

    @Test
    @DisplayName("비활성화 중인 카테고리를 대표로 지정하면 끝나기를 기다린 뒤 거절해, 비활성 카테고리가 대표로 남지 않는다")
    fun waitsForDeactivation() {
        category(category)
        val closing = category()
        val id = create("{${required()}}").id()
        val request = body("1", """"categoryCodes":["$closing"],"primaryCategoryCode":"$closing"""")
        val sessionToken = token

        val status =
            runBlocking {
                suspendTransaction(db = PostgresTestDatabase.owner) {
                    exec("UPDATE place_categories SET active = false WHERE code = '$closing'")
                    val updating =
                        this@runBlocking.async(Dispatchers.IO) {
                            api
                                .call(HttpMethod.PATCH, "/api/v1/places/$id", sessionToken, request)
                                .expectBody()
                                .returnResult()
                                .status
                                .value()
                        }
                    awaitBlockedByThisTransaction(updating)
                    updating
                }.await()
            }

        assertThat(status).isEqualTo(400)
        assertThat(get(id)["place"]["primaryCategory"]["code"].asString()).isEqualTo(category)
    }

    @Test
    @DisplayName("없는 사진 업로드는 409, 이 장소에 없는 사진은 400이고 장소를 저장하지 않는다")
    fun rejectsUnavailablePhotos() {
        category(category)
        val upload = """"photos":[{"uploadId":"${UUID.randomUUID()}","source":null}]"""
        val name = uniqueCode()
        api.error(409, "PLACE_PHOTO_UPLOAD_UNAVAILABLE", HttpMethod.POST, "/api/v1/places", token, "{${required(name)},$upload}")
        assertThat(api.success(200, HttpMethod.GET, "/api/v1/places?q=$name", token)["items"].size()).isZero()

        val id = create("{${required()}}").id()
        patchError(409, "PLACE_PHOTO_UPLOAD_UNAVAILABLE", id, "1", """"name":"새 이름",$upload""")
        val foreign = patchError(400, "PLACE_INVALID", id, "1", """"name":"새 이름","photos":[{"photoId":"${UUID.randomUUID()}"}]""")
        assertThat(api.fieldErrors(foreign)).containsExactly("photos:UNKNOWN_PHOTO")
        assertThat(get(id)["version"].asString()).isEqualTo("1")
    }

    @Test
    @DisplayName("사진 URL을 서명하지 못하면 저장도 되돌려, 값과 버전이 그대로다")
    fun rollsBackWhenPhotosCannotBeSigned() {
        val name = uniqueCode()
        val id =
            runBlocking { places.create(NewPlace(name)).also { places.addPhoto(it, 1, "$name/1") } }.toString()

        patchError(500, "INTERNAL_ERROR", id, "1", """"name":"새 이름"""")

        val stored =
            runBlocking {
                suspendTransaction(db = PostgresTestDatabase.owner) {
                    exec("SELECT name || ',' || edit_version FROM places WHERE id = '$id'", explicitStatementType = StatementType.SELECT) {
                        it.get(0, String::class.java)!!
                    }!!.single()
                }
            }
        assertThat(stored).isEqualTo("$name,1")
    }

    @Test
    @DisplayName("새 사진을 연결한 뒤 URL을 서명하지 못하면 연결과 업로드 소비도 되돌려, 같은 업로드를 다시 쓸 수 있다")
    fun rollsBackAttachedPhotos() {
        val admin = runBlocking { admins.createAdmin() }
        val id = runBlocking { places.create(NewPlace("장소")) }
        val uploadId = UUID.randomUUID()
        val key = "places/$uploadId.webp"
        runBlocking {
            suspendTransaction(db = PostgresTestDatabase.owner) {
                exec(
                    "INSERT INTO place_photo_uploads (id, created_by_admin_id, status, display_storage_key, upload_expires_at, " +
                        "unattached_expires_at, created_at) VALUES ('$uploadId', '${admin.id}', 'READY', '$key', now(), " +
                        "now() + interval '1 hour', now())",
                )
            }
        }

        val request = body("1", """"photos":[{"uploadId":"$uploadId"}]""")
        api.error(500, "INTERNAL_ERROR", HttpMethod.PATCH, "/api/v1/places/$id", admins.sessionOf(admin.id), request)

        val stored =
            runBlocking {
                suspendTransaction(db = PostgresTestDatabase.owner) {
                    exec(
                        "SELECT concat_ws(',', u.status, u.display_storage_key, p.edit_version, " +
                            "(SELECT count(*) FROM place_photos WHERE place_id = p.id)) " +
                            "FROM place_photo_uploads u, places p WHERE u.id = '$uploadId' AND p.id = '$id'",
                        explicitStatementType = StatementType.SELECT,
                    ) { it.get(0, String::class.java)!! }!!.single()
                }
            }
        assertThat(stored).isEqualTo("READY,$key,1,0")
    }

    @Test
    @DisplayName("본문만으로 알 수 있는 값 오류는 버전 충돌이나 없는 장소보다 먼저 알린다")
    fun reportsBodyErrorsFirst() {
        category(category)
        val id = create("{${required()}}").id()
        val cases =
            listOf(
                """"name":" """" to "name:REQUIRED",
                """"openedOn":"2999-01-01"""" to "openedOn:UNSUPPORTED_VALUE",
                """"businessStatusSource":"전화"""" to "businessStatusVerifiedAt:REQUIRED",
                """"categoryCodes":["$category"],"primaryCategoryCode":"${uniqueCode()}"""" to "primaryCategoryCode:UNSUPPORTED_VALUE",
            )
        cases.forEach { (fields, expected) ->
            listOf(id, UUID.randomUUID().toString()).forEach { place ->
                assertThat(api.fieldErrors(patchError(400, "PLACE_INVALID", place, "9", fields))).`as`(fields).containsExactly(expected)
            }
        }
    }

    @Test
    @DisplayName("확인 정보 한쪽만 null로 보내면, 상태가 바뀔 때는 생략한 쪽까지 알리고 그대로면 null로 보낸 쪽만 알린다")
    fun reportsMissingVerificationByStatusChange() {
        category(category)
        val verification = """"businessStatusSource":"전화","businessStatusVerifiedAt":"2026-01-02T03:04:05Z""""
        val operating = create("{${required()},$verification}").id()
        val closed = create("{${required()},\"businessStatus\":\"closed\",$verification}").id()
        val places = mapOf("operating" to operating, "closed" to closed)
        val fields = listOf("businessStatusSource", "businessStatusVerifiedAt")

        places.forEach { (stored, id) ->
            places.keys.forEach { requested ->
                fields.forEach { cleared ->
                    val error = patchError(400, "PLACE_INVALID", id, "1", """"businessStatus":"$requested","$cleared":null""")
                    val missing = if (requested == stored) listOf(cleared) else fields
                    assertThat(api.fieldErrors(error))
                        .`as`("$stored → $requested, $cleared")
                        .containsExactlyElementsOf(missing.map { "$it:REQUIRED" })
                }
            }
        }
    }

    @Test
    @DisplayName("이름은 정리한 뒤 100 코드 포인트까지, 확인 시각은 서기 1년부터 받는다")
    fun acceptsBoundaryValues() {
        category(category)
        val name = "😀".repeat(100)
        val verification = """"businessStatusSource":"전화","businessStatusVerifiedAt":"0001-01-01T00:00:00Z""""

        val created = create("{${required(" $name ")},$verification}")

        assertThat(created["place"]["name"].asString()).isEqualTo(name)
        assertThat(created["businessStatusVerifiedAt"].asString()).isEqualTo("0001-01-01T00:00:00Z")
    }

    @Test
    @DisplayName("주소의 공백은 유니코드 White_Space로 판정해 일반 공백 한 칸으로 줄이고, 그것뿐이면 비운다")
    fun normalizesAddressSpaces() {
        category(category)
        val created = create("""{${required()},"roadAddress":"\u00a0서울\u00a0 중구\u00a0","lotAddress":" \u00a0 "}""")

        assertThat(created["place"]["roadAddress"].asString()).isEqualTo("서울 중구")
        assertThat(created["place"]["lotAddress"].isNull).isTrue()

        val others = create("""{${required()},"roadAddress":"\u3000서울\u0085중구\n","lotAddress":"\u001c서울"}""")
        assertThat(others["place"]["roadAddress"].asString()).isEqualTo("서울 중구")
        assertThat(others["place"]["lotAddress"].asString()).isEqualTo("\u001c서울")
    }

    @Test
    @DisplayName("SUPERADMIN이 아니면 장소가 있는지와 관계없이 403, 허용하지 않은 출처도 403, 없는 장소는 404다")
    fun checksAccess() {
        category(category)
        val id = create("{${required()}}").id()
        val noRole = tokenOf()
        api.error(403, "FORBIDDEN", HttpMethod.POST, "/api/v1/places", noRole, "{${required()}}")
        listOf(id, UUID.randomUUID().toString()).forEach {
            api.error(403, "FORBIDDEN", HttpMethod.PATCH, "/api/v1/places/$it", noRole, body("1", ""))
        }
        patchError(404, "NOT_FOUND", UUID.randomUUID().toString(), "1", "")
        listOf(HttpMethod.POST to "/api/v1/places", HttpMethod.PATCH to "/api/v1/places/$id").forEach { (method, uri) ->
            api.call(method, uri, token, body("1", """"name":"새 이름""""), origin = "https://evil.example").expectStatus().isForbidden
        }
        assertThat(get(id)["version"].asString()).isEqualTo("1")
    }

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun database(registry: DynamicPropertyRegistry) = PostgresTestDatabase.registerR2dbc(registry)
    }
}
