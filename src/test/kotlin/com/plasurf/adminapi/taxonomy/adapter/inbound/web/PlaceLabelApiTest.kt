package com.plasurf.adminapi.taxonomy.adapter.inbound.web

import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.support.AdminFixtures
import com.plasurf.adminapi.support.PostgresTestDatabase
import com.plasurf.adminapi.support.TaxonomyFixtures
import com.plasurf.adminapi.support.TaxonomyFixtures.Companion.uniqueCode
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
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

// 레이블 목록·등록·수정을 실제 PostgreSQL(plasurf-infra 마이그레이션 적용)로 확인한다.
// plasurf-docs design/api/admin.md "레이블 목록 조회", "레이블 등록", "레이블 수정", "분류 코드 형식과 오류",
// "분류 사용 장소 수", "분류 이름과 활성 여부", "분류 설명과 레이블 타입", openapi/admin/taxonomy.yaml
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PlaceLabelApiTest {
    @LocalServerPort
    private var port: Int = 0

    @Autowired
    private lateinit var database: R2dbcDatabase

    @Autowired
    private lateinit var jsonMapper: JsonMapper

    private val admins by lazy { AdminFixtures(database) }
    private val taxonomy by lazy { TaxonomyFixtures(database) }
    private val api by lazy { TaxonomyApiClient(port, jsonMapper) }

    private val superadminToken by lazy {
        admins.sessionOf(
            runBlocking { admins.createAdmin(activeRoles = setOf(AdminRole.SUPERADMIN)) }.id,
        )
    }

    private fun create(body: String) = api.success(201, HttpMethod.POST, "/api/v1/place-labels", superadminToken, body)

    private fun update(
        code: String,
        body: String,
    ) = api.success(200, HttpMethod.PATCH, "/api/v1/place-labels/$code", superadminToken, body)

    private fun createError(
        body: String,
        status: Int,
        code: String,
    ) = api.error(status, code, HttpMethod.POST, "/api/v1/place-labels", superadminToken, body)

    private fun updateError(
        path: String,
        body: String,
        status: Int,
        code: String,
    ) = api.error(status, code, HttpMethod.PATCH, "/api/v1/place-labels/$path", superadminToken, body)

    private fun stored(code: String) = runBlocking { taxonomy.storedLabel(code) }

    private fun assertLabel(
        body: JsonNode,
        code: String,
        name: String,
        active: Boolean,
        placeCount: Int,
    ) {
        assertThat(body.propertyNames().asSequence().toSet())
            .containsExactlyInAnyOrder("code", "name", "description", "type", "active", "placeCount")
        assertThat(body["code"].asString()).isEqualTo(code)
        assertThat(body["name"].asString()).isEqualTo(name)
        assertThat(body["active"].asBoolean()).isEqualTo(active)
        assertThat(body["placeCount"].asInt()).isEqualTo(placeCount)
    }

    @Test
    @DisplayName("목록은 code(코드 포인트 순) 오름차순이고 nextCursor로 빠짐없이 이어 읽으며, placeCount는 부여된 장소 수(폐업 포함)다")
    fun listsInCodePointOrderWithPlaceCounts() {
        val prefix = uniqueCode()
        // 기본 정렬 규칙(en_US)은 _를 무시해 "_z"를 "a" 뒤에 두지만, 코드 포인트 순서는 '1' < '_' < 'a'다.
        val expected = listOf("${prefix}1", "${prefix}_z", "${prefix}a")
        runBlocking {
            val ids = expected.reversed().map { taxonomy.createLabel(code = it, active = it != expected[0]) }.reversed()
            listOf("OPERATING", "CLOSED").forEach { status -> taxonomy.assignLabel(taxonomy.createPlace(status), ids[1]) }
        }

        listOf(1, 2, 100).forEach { limit ->
            val codes = api.allCodes("/api/v1/place-labels", superadminToken, limit)
            assertThat(codes).doesNotHaveDuplicates()
            assertThat(codes.filter { it.startsWith(prefix) }).`as`("limit=$limit").containsExactlyElementsOf(expected)
        }
        val items = allItems()
        assertLabel(items.getValue(expected[0]), expected[0], "레이블", false, 0)
        assertLabel(items.getValue(expected[1]), expected[1], "레이블", true, 2)
    }

    @Test
    @DisplayName("등록하면 201과 레이블을 돌려주고 active를 생략하면 true다")
    fun createsLabel() {
        val code = uniqueCode("_pet")
        assertLabel(create("""{"code":"$code","name":" 반려동물 동반 ","type":"amenity"}"""), code, "반려동물 동반", true, 0)
        assertThat(stored(code)!!.active).isTrue()

        val inactive = uniqueCode()
        assertLabel(create("""{"code":"$inactive","name":"주차","type":"amenity","active":false}"""), inactive, "주차", false, 0)
        assertThat(allItems()).containsKeys(code, inactive)
        assertThat(create("""{"code":"zq","name":"짧은 코드","type":"amenity"}""")["code"].asString()).isEqualTo("zq")
    }

    @Test
    @DisplayName("본문 code 누락·타입 오류는 fieldErrors 없는 VALIDATION_FAILED, 형식 오류는 TAXONOMY_INVALID, 중복은 비활성 포함 409 CODE_DUPLICATE다")
    fun rejectsInvalidOrDuplicateCode() {
        assertThat(api.fieldErrors(createError("""{"name":"주차","type":"amenity"}""", 400, "VALIDATION_FAILED"))).isEmpty()
        assertThat(api.fieldErrors(createError("""{"code":1,"name":"주차","type":"amenity"}""", 400, "VALIDATION_FAILED"))).isEmpty()
        listOf("P", "pet-friendly", "9pet", "a".repeat(33)).forEach { code ->
            assertThat(api.fieldErrors(createError("""{"code":"$code","name":"주차","type":"amenity"}""", 400, "TAXONOMY_INVALID")))
                .`as`(code)
                .containsExactly("code:INVALID_FORMAT")
        }
        listOf(
            """{"code":"${uniqueCode()}","type":"amenity"}""",
            """{"code":"${uniqueCode()}","name":null,"type":"amenity"}""",
            """{"code":"${uniqueCode()}","name":"주차","active":null,"type":"amenity"}""",
            """{"code":"Bad","name":"주차","active":"yes","type":"amenity"}""",
        ).forEach { body -> assertThat(api.fieldErrors(createError(body, 400, "VALIDATION_FAILED"))).`as`(body).isEmpty() }

        val existing = uniqueCode()
        runBlocking { taxonomy.createLabel(code = existing, name = "기존", active = false) }
        assertThat(api.fieldErrors(createError("""{"code":"$existing","name":"새 이름","type":"amenity"}""", 409, "CODE_DUPLICATE")))
            .containsExactly("code:DUPLICATE")
        assertThat(stored(existing)!!.name).isEqualTo("기존")
        // 카테고리와 레이블은 고유성을 각각 검사한다.
        val categoryCode = uniqueCode()
        runBlocking { taxonomy.createCategory(code = categoryCode) }
        assertLabel(create("""{"code":"$categoryCode","name":"같은 코드","type":"amenity"}"""), categoryCode, "같은 코드", true, 0)
    }

    @Test
    @DisplayName("name은 정리한 뒤 1~50 코드 포인트다. 비면 REQUIRED, 넘으면 TOO_LONG, 저장할 수 없는 문자는 INVALID_FORMAT이다")
    fun validatesName() {
        val code = uniqueCode()
        runBlocking { taxonomy.createLabel(code = code, name = "기존") }
        // 짝이 없는 서로게이트와 널 문자는 JSON 이스케이프로 보낸다.
        mapOf(
            "" to "REQUIRED",
            " \\t\\n " to "REQUIRED",
            "가".repeat(51) to "TOO_LONG",
            "😀".repeat(51) to "TOO_LONG",
            "이\\u0000름" to "INVALID_FORMAT",
            "이\\ud800름" to "INVALID_FORMAT",
        ).forEach { (name, reason) ->
            val created = createError("""{"code":"${uniqueCode()}","name":"$name","type":"amenity"}""", 400, "TAXONOMY_INVALID")
            assertThat(api.fieldErrors(created)).`as`(name).containsExactly("name:$reason")
            assertThat(api.fieldErrors(updateError(code, """{"name":"$name"}""", 400, "TAXONOMY_INVALID")))
                .`as`(name)
                .containsExactly("name:$reason")
        }
        assertThat(stored(code)!!.name).isEqualTo("기존")

        // 길이는 앞뒤 공백 제거와 NFC 뒤에 코드 포인트로 센다. 이모지는 UTF-16으로는 두 글자, 풀어 쓴 "가"는 두 코드 포인트다.
        listOf("😀".repeat(50) to "😀".repeat(50), "  ${"\\u1100\\u1161".repeat(50)}  " to "가".repeat(50), "넓은  마당" to "넓은  마당")
            .forEach { (input, expected) ->
                assertThat(update(code, """{"name":"$input"}""")["name"].asString()).isEqualTo(expected)
                assertThat(stored(code)!!.name).isEqualTo(expected)
            }
    }

    @Test
    @DisplayName("설명과 타입은 등록·수정에서 저장하고, 생략하면 유지하며, 설명은 null이나 빈 문자열이면 비운다")
    fun storesDescriptionAndType() {
        val code = uniqueCode()
        val created = create("""{"code":"$code","name":"주차","type":"visit_condition","description":" 차를 댈 수 있다 "}""")
        assertThat(created["type"].asString()).isEqualTo("visit_condition")
        assertThat(created["description"].asString()).isEqualTo("차를 댈 수 있다")

        val renamed = update(code, """{"name":"주차장"}""")
        assertThat(renamed["type"].asString()).isEqualTo("visit_condition")
        assertThat(renamed["description"].asString()).isEqualTo("차를 댈 수 있다")

        update(code, """{"type":"amenity"}""")
        val listed = allItems().getValue(code)
        assertThat(listed["type"].asString()).isEqualTo("amenity")
        assertThat(listed["description"].asString()).isEqualTo("차를 댈 수 있다")

        listOf("null", "\" \\n \"").forEach { empty ->
            update(code, """{"description":"다시 채움"}""")
            assertThat(stored(code)!!.description).isEqualTo("다시 채움")
            assertThat(update(code, """{"description":$empty}""")["description"].isNull).`as`(empty).isTrue()
            assertThat(stored(code)!!.description).isNull()
        }
        assertThat(stored(code)!!.type).isEqualTo("amenity")
    }

    @Test
    @DisplayName("설명은 정리한 뒤 500 코드 포인트까지다. 넘으면 TOO_LONG, 저장할 수 없는 문자는 INVALID_FORMAT, 문자열이 아니면 VALIDATION_FAILED다")
    fun validatesDescription() {
        val code = uniqueCode()
        runBlocking { taxonomy.createLabel(code = code) }
        mapOf("가".repeat(501) to "TOO_LONG", "설\\u0000명" to "INVALID_FORMAT", "설\\ud800명" to "INVALID_FORMAT").forEach { (text, reason) ->
            val body = """{"code":"${uniqueCode()}","name":"주차","type":"menu","description":"$text"}"""
            assertThat(api.fieldErrors(createError(body, 400, "TAXONOMY_INVALID"))).containsExactly("description:$reason")
            assertThat(api.fieldErrors(updateError(code, """{"description":"$text"}""", 400, "TAXONOMY_INVALID")))
                .containsExactly("description:$reason")
        }
        listOf("1", "true", "[]").forEach { value ->
            assertThat(api.fieldErrors(updateError(code, """{"description":$value}""", 400, "VALIDATION_FAILED"))).`as`(value).isEmpty()
        }
        assertThat(stored(code)!!.description).isNull()
        update(code, """{"description":" ${"😀".repeat(500)} "}""")
        assertThat(stored(code)!!.description).isEqualTo("😀".repeat(500))
    }

    @Test
    @DisplayName("타입은 등록에 필수다. 생략하거나 문자열이 아니면 VALIDATION_FAILED, 목록에 없으면 TAXONOMY_INVALID다")
    fun validatesType() {
        val code = uniqueCode()
        assertThat(api.fieldErrors(createError("""{"code":"$code","name":"주차"}""", 400, "VALIDATION_FAILED"))).isEmpty()
        runBlocking { taxonomy.createLabel(code = code, type = "menu") }
        listOf("null", "1").forEach { value ->
            val body = """{"code":"${uniqueCode()}","name":"주차","type":$value}"""
            assertThat(api.fieldErrors(createError(body, 400, "VALIDATION_FAILED"))).`as`(value).isEmpty()
            assertThat(api.fieldErrors(updateError(code, """{"type":$value}""", 400, "VALIDATION_FAILED"))).`as`(value).isEmpty()
        }
        listOf("", "Menu", "visitCondition").forEach { value ->
            val body = """{"code":"${uniqueCode()}","name":"주차","type":"$value"}"""
            assertThat(api.fieldErrors(createError(body, 400, "TAXONOMY_INVALID"))).`as`(value).containsExactly("type:UNSUPPORTED_VALUE")
            assertThat(api.fieldErrors(updateError(code, """{"type":"$value"}""", 400, "TAXONOMY_INVALID")))
                .`as`(value)
                .containsExactly("type:UNSUPPORTED_VALUE")
        }
        assertThat(stored(code)!!.type).isEqualTo("menu")
    }

    // CONTRACT-GAP(#75): plasurf-infra가 type에 필수 제약을 걸면 지운다.
    @Test
    @DisplayName("타입이 없는 기존 레이블은 type을 null로 보여 주고, 다른 필드를 고쳐도 되며, 타입을 지정할 수 있다")
    fun showsLabelWithoutTypeAsNull() {
        val code = uniqueCode()
        runBlocking { taxonomy.createLabel(code = code, type = null) }

        assertThat(allItems().getValue(code)["type"].isNull).isTrue()
        assertThat(update(code, """{"name":"주차"}""")["type"].isNull).isTrue()
        assertThat(update(code, """{"type":"amenity"}""")["type"].asString()).isEqualTo("amenity")
        assertThat(stored(code)!!.type).isEqualTo("amenity")
    }

    @Test
    @DisplayName("수정은 보낸 필드만 바꾸고, 비활성화해도 기존 연결과 placeCount를 유지한다")
    fun updatesLabel() {
        val code = uniqueCode()
        runBlocking { taxonomy.assignLabel(taxonomy.createPlace(), taxonomy.createLabel(code = code, name = "주차")) }
        val createdAt = stored(code)!!.createdAt

        assertLabel(update(code, """{"active":false}"""), code, "주차", false, 1)
        assertLabel(update(code, """{"name":"무료 주차"}"""), code, "무료 주차", false, 1)
        assertLabel(update(code, "{}"), code, "무료 주차", false, 1)
        assertThat(stored(code)!!.updatedAt).isAfter(createdAt)
    }

    @Test
    @DisplayName("수정 경로 형식 오류는 fieldErrors 없는 VALIDATION_FAILED, 없으면 404, 본문의 null·타입 오류는 VALIDATION_FAILED다")
    fun rejectsInvalidUpdate() {
        listOf("Parking", "p", "pet-friendly").forEach { path ->
            assertThat(api.fieldErrors(updateError(path, """{"name":"주차"}""", 400, "VALIDATION_FAILED")))
                .`as`(path)
                .isEmpty()
        }
        updateError(uniqueCode(), """{"name":"주차"}""", 404, "NOT_FOUND")

        val code = uniqueCode()
        runBlocking { taxonomy.createLabel(code = code, name = "주차") }
        listOf("""{"name":null}""", """{"name":1}""", """{"active":null}""", """{"active":0}""").forEach { body ->
            assertThat(api.fieldErrors(updateError(code, body, 400, "VALIDATION_FAILED"))).`as`(body).isEmpty()
        }
        assertThat(stored(code)!!.name).isEqualTo("주차")
    }

    // 권한을 대상 존재보다 먼저 봐서, 권한 없는 관리자에게 코드가 있는지가 403과 404의 차이로 드러나지 않는다.
    @Test
    @DisplayName("SUPERADMIN이 아니면 목록·등록·수정이 대상이 있든 없든 403 FORBIDDEN이고, Origin이 없는 변경 요청도 403이다")
    fun rejectsWithoutPermissionOrOrigin() {
        val existing = uniqueCode()
        runBlocking { taxonomy.createLabel(code = existing, name = "주차") }
        val noRole = admins.sessionOf(runBlocking { admins.createAdmin(activeRoles = emptySet()) }.id)
        val newCode = uniqueCode()

        api.error(403, "FORBIDDEN", HttpMethod.GET, "/api/v1/place-labels", noRole)
        api.error(403, "FORBIDDEN", HttpMethod.POST, "/api/v1/place-labels", noRole, """{"code":"$newCode","name":"주차","type":"amenity"}""")
        api.error(403, "FORBIDDEN", HttpMethod.PATCH, "/api/v1/place-labels/$existing", noRole, """{"name":"바꿈"}""")
        api.error(403, "FORBIDDEN", HttpMethod.PATCH, "/api/v1/place-labels/${uniqueCode()}", noRole, """{"name":"바꿈"}""")
        api
            .call(
                HttpMethod.POST,
                "/api/v1/place-labels",
                superadminToken,
                """{"code":"$newCode","name":"주차","type":"amenity"}""",
                origin = null,
            ).expectStatus()
            .isForbidden
        api
            .call(HttpMethod.PATCH, "/api/v1/place-labels/$existing", superadminToken, """{"name":"바꿈"}""", origin = null)
            .expectStatus()
            .isForbidden

        assertThat(stored(newCode)).isNull()
        assertThat(stored(existing)!!.name).isEqualTo("주차")
    }

    @Test
    @DisplayName("limit가 범위 밖이면 VALIDATION_FAILED, 잘못되거나 다른 관리자·다른 목록의 커서는 INVALID_CURSOR다")
    fun rejectsInvalidPageInput() {
        runBlocking { repeat(2) { taxonomy.createLabel() } }
        runBlocking { repeat(2) { taxonomy.createCategory() } }
        val cursor = api.success(200, HttpMethod.GET, "/api/v1/place-labels?limit=1", superadminToken)["nextCursor"].asString()
        val categoryCursor = api.success(200, HttpMethod.GET, "/api/v1/place-categories?limit=1", superadminToken)["nextCursor"].asString()
        val otherToken = admins.sessionOf(runBlocking { admins.createAdmin() }.id)

        listOf("0", "101").forEach { limit ->
            api.error(400, "VALIDATION_FAILED", HttpMethod.GET, "/api/v1/place-labels?limit=$limit", superadminToken)
        }
        listOf("garbage" to superadminToken, cursor to otherToken, categoryCursor to superadminToken).forEach { (value, token) ->
            api.error(400, "INVALID_CURSOR", HttpMethod.GET, "/api/v1/place-labels?cursor=${api.encode(value)}", token)
        }
    }

    private fun allItems(): Map<String, JsonNode> {
        val items = mutableMapOf<String, JsonNode>()
        var cursor: String? = null
        do {
            val page =
                api.success(
                    200,
                    HttpMethod.GET,
                    "/api/v1/place-labels?limit=100" + (cursor?.let { "&cursor=${api.encode(it)}" } ?: ""),
                    superadminToken,
                )
            (0 until page["items"].size()).forEach { items[page["items"][it]["code"].asString()] = page["items"][it] }
            cursor = page["nextCursor"].takeUnless { it.isNull }?.asString()
        } while (cursor != null)
        return items
    }

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun database(registry: DynamicPropertyRegistry) = PostgresTestDatabase.registerR2dbc(registry)
    }
}
