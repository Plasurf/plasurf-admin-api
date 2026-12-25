package com.plasurf.adminapi.taxonomy.adapter.inbound.web

import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.support.AdminFixtures
import com.plasurf.adminapi.support.PostgresTestDatabase
import com.plasurf.adminapi.support.TaxonomyFixtures
import com.plasurf.adminapi.support.TaxonomyFixtures.Companion.uniqueCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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
import java.util.UUID

// 카테고리 목록·등록·수정을 실제 PostgreSQL(plasurf-infra 마이그레이션 적용)로 확인한다.
// plasurf-docs design/api/admin.md "카테고리 목록 조회", "카테고리 등록", "카테고리 수정", "카테고리 아이콘 코드",
// "분류 코드 형식과 오류", "분류 사용 장소 수", "분류 이름과 활성 여부", openapi/admin/taxonomy.yaml
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PlaceCategoryApiTest {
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

    private fun create(
        body: String,
        token: String = superadminToken,
    ) = api.success(201, HttpMethod.POST, "/api/v1/place-categories", token, body)

    private fun update(
        code: String,
        body: String,
        token: String = superadminToken,
    ) = api.success(200, HttpMethod.PATCH, "/api/v1/place-categories/$code", token, body)

    private fun createError(
        body: String,
        status: Int,
        code: String,
    ) = api.error(status, code, HttpMethod.POST, "/api/v1/place-categories", superadminToken, body)

    private fun updateError(
        path: String,
        body: String,
        status: Int,
        code: String,
    ) = api.error(status, code, HttpMethod.PATCH, "/api/v1/place-categories/$path", superadminToken, body)

    private fun stored(code: String) = runBlocking { taxonomy.storedCategory(code) }

    private fun assertCategory(
        body: JsonNode,
        code: String,
        name: String,
        active: Boolean,
        sortOrder: Int,
        iconCode: String,
        placeCount: Int,
        primaryPlaceCount: Int,
    ) {
        assertThat(body.propertyNames().asSequence().toSet())
            .containsExactlyInAnyOrder(
                "code",
                "name",
                "description",
                "active",
                "sortOrder",
                "iconCode",
                "placeCount",
                "primaryPlaceCount",
            )
        assertThat(body["code"].asString()).isEqualTo(code)
        assertThat(body["name"].asString()).isEqualTo(name)
        assertThat(body["active"].asBoolean()).isEqualTo(active)
        assertThat(body["sortOrder"].asInt()).isEqualTo(sortOrder)
        assertThat(body["iconCode"].asString()).isEqualTo(iconCode)
        assertThat(body["placeCount"].asInt()).isEqualTo(placeCount)
        assertThat(body["primaryPlaceCount"].asInt()).isEqualTo(primaryPlaceCount)
    }

    @Test
    @DisplayName("목록은 sortOrder, code(코드 포인트 순) 오름차순이고 nextCursor로 빠짐없이 이어 읽는다")
    fun listsInSortOrderThenCodePointOrder() {
        // 다른 테스트의 카테고리도 섞여 있어, 이 테스트가 만든 코드만 골라 순서를 본다. sortOrder는 다른 테스트와 겹치지 않게 고른다.
        val base = 1_000_000 + (0 until 1_000_000).random()
        val prefix = uniqueCode()
        // 기본 정렬 규칙(en_US)은 _를 무시해 "_z"를 "a" 뒤에 두지만, 코드 포인트 순서는 '1' < '_' < 'a'다.
        val sameOrder = listOf("${prefix}1", "${prefix}_z", "${prefix}a")
        val first = "${prefix}zz"
        val last = "${prefix}0"
        runBlocking {
            taxonomy.createCategory(code = last, sortOrder = base + 2)
            sameOrder.reversed().forEach { taxonomy.createCategory(code = it, sortOrder = base + 1) }
            taxonomy.createCategory(code = first, sortOrder = base)
        }

        val mine = setOf(first, last) + sameOrder
        listOf(1, 2, 100).forEach { limit ->
            val codes = api.allCodes("/api/v1/place-categories", superadminToken, limit)
            assertThat(codes).doesNotHaveDuplicates()
            assertThat(codes.filter { it in mine }).`as`("limit=$limit").containsExactly(first, *sameOrder.toTypedArray(), last)
        }
    }

    @Test
    @DisplayName("placeCount는 부여된 장소 수(폐업·휴업 포함), primaryPlaceCount는 그중 대표로 쓰는 장소 수이고 연결이 없으면 0이다")
    fun countsPlacesUsingCategory() {
        val used = uniqueCode()
        val unused = uniqueCode()
        val sortOrder = 2_000_000 + (0 until 1_000_000).random()
        runBlocking {
            val usedId = taxonomy.createCategory(code = used, sortOrder = sortOrder, iconCode = "book")
            taxonomy.createCategory(code = unused, sortOrder = sortOrder, active = false)
            val other = taxonomy.createCategory()
            listOf("OPERATING", "CLOSED", "TEMPORARILY_CLOSED").forEach { status ->
                val place = taxonomy.createPlace(status)
                taxonomy.assignCategory(place, usedId, primary = status != "OPERATING")
            }
            // 다른 카테고리를 대표로 쓰고 이 카테고리는 일반으로만 쓰는 장소
            val place = taxonomy.createPlace()
            taxonomy.assignCategory(place, other, primary = true)
            taxonomy.assignCategory(place, usedId, primary = false)
        }

        val items = allItems()
        assertCategory(items.getValue(used), used, "카테고리", true, sortOrder, "book", placeCount = 4, primaryPlaceCount = 2)
        assertCategory(items.getValue(unused), unused, "카테고리", false, sortOrder, "coffee", placeCount = 0, primaryPlaceCount = 0)
    }

    @Test
    @DisplayName("등록하면 201과 카테고리를 돌려주고, sortOrder를 생략하면 0, active를 생략하면 true다")
    fun createsCategory() {
        val code = uniqueCode("_x")
        val body = create("""{"code":"$code","name":"  카페 ","iconCode":"coffee"}""")

        // name은 앞뒤 공백을 지우고 저장한다(공통 입력 기준).
        assertCategory(body, code, "카페", true, 0, "coffee", 0, 0)
        val stored = stored(code)!!
        assertThat(stored.name).isEqualTo("카페")
        assertThat(stored.sortOrder).isZero()
        assertThat(stored.active).isTrue()
        assertThat(stored.updatedAt).isEqualTo(stored.createdAt)
        assertThat(allItems()).containsKey(code)

        val explicit = uniqueCode()
        val explicitBody = create("""{"code":"$explicit","name":"공원","iconCode":"map-pin","sortOrder":-3,"active":false}""")
        assertCategory(explicitBody, explicit, "공원", false, -3, "map-pin", 0, 0)
    }

    @Test
    @DisplayName("본문 code가 없거나 문자열이 아니면 fieldErrors 없는 VALIDATION_FAILED, 형식이 틀리면 TAXONOMY_INVALID와 code·INVALID_FORMAT이다")
    fun rejectsInvalidBodyCode() {
        assertThat(api.fieldErrors(createError("""{"name":"카페","iconCode":"coffee"}""", 400, "VALIDATION_FAILED"))).isEmpty()
        listOf("null", "123", "true", "[\"cafe\"]", "{}").forEach { code ->
            assertThat(api.fieldErrors(createError("""{"code":$code,"name":"카페","iconCode":"coffee"}""", 400, "VALIDATION_FAILED")))
                .`as`(code)
                .isEmpty()
        }
        // 입력값 그대로 검사한다. 공백을 지우거나 소문자로 바꾸지 않는다.
        listOf("a", "Cafe", "1cafe", "_cafe", "ca-fe", " cafe", "cafe ", "카페", "", "a".repeat(33), "ca\\u0000fe").forEach { code ->
            val error = createError("""{"code":"$code","name":"카페","iconCode":"coffee"}""", 400, "TAXONOMY_INVALID")
            assertThat(api.fieldErrors(error)).`as`(code).containsExactly("code:INVALID_FORMAT")
        }
        // 경계: 2자와 32자는 받는다.
        // 2자 코드는 겹치기 쉬워 이 테스트만 쓰는 고정 값이다. 테스트 DB는 JVM마다 새로 만든다.
        assertThat(create("""{"code":"zq","name":"카페","iconCode":"coffee"}""")["code"].asString()).isEqualTo("zq")
        val longest = uniqueCode().padEnd(32, '_')
        assertThat(create("""{"code":"$longest","name":"카페","iconCode":"coffee"}""")["code"].asString()).isEqualTo(longest)
    }

    @Test
    @DisplayName("같은 코드가 있으면 비활성 카테고리라도 409 CODE_DUPLICATE와 code·DUPLICATE이고 기존 값을 바꾸지 않는다")
    fun rejectsDuplicateCode() {
        val code = uniqueCode()
        runBlocking { taxonomy.createCategory(code = code, name = "기존", active = false) }

        val error = createError("""{"code":"$code","name":"새 이름","iconCode":"wine"}""", 409, "CODE_DUPLICATE")

        assertThat(api.fieldErrors(error)).containsExactly("code:DUPLICATE")
        assertThat(stored(code)!!.name).isEqualTo("기존")
    }

    @Test
    @DisplayName("같은 코드를 동시에 등록하면 한쪽만 201이고 다른 쪽은 409 CODE_DUPLICATE다")
    fun concurrentCreateOfSameCodeConflicts() {
        val code = uniqueCode()
        val body = """{"code":"$code","name":"카페","iconCode":"coffee"}"""
        val token = superadminToken

        val statuses =
            runBlocking(Dispatchers.IO) {
                (1..4)
                    .map {
                        async {
                            api
                                .call(HttpMethod.POST, "/api/v1/place-categories", token, body)
                                .expectBody()
                                .returnResult()
                                .status
                                .value()
                        }
                    }.awaitAll()
            }

        assertThat(statuses.sorted()).containsExactly(201, 409, 409, 409)
    }

    @Test
    @DisplayName(
        "iconCode를 등록에서 생략하거나 문자열이 아니면 fieldErrors 없는 VALIDATION_FAILED, 지원하지 않는 문자열이면 TAXONOMY_INVALID와 iconCode·UNSUPPORTED_VALUE다",
    )
    fun rejectsInvalidIcon() {
        val code = uniqueCode()
        assertThat(api.fieldErrors(createError("""{"code":"$code","name":"카페"}""", 400, "VALIDATION_FAILED"))).isEmpty()
        listOf("null", "1", "true", "[\"coffee\"]").forEach { icon ->
            assertThat(api.fieldErrors(createError("""{"code":"$code","name":"카페","iconCode":$icon}""", 400, "VALIDATION_FAILED")))
                .`as`(icon)
                .isEmpty()
        }
        listOf("\"heart\"", "\"Coffee\"", "\"\"").forEach { icon ->
            assertThat(api.fieldErrors(createError("""{"code":"$code","name":"카페","iconCode":$icon}""", 400, "TAXONOMY_INVALID")))
                .`as`(icon)
                .containsExactly("iconCode:UNSUPPORTED_VALUE")
        }
        // 값 오류가 여럿이면 모두 알린다.
        assertThat(api.fieldErrors(createError("""{"code":"Bad","name":" ","iconCode":"heart"}""", 400, "TAXONOMY_INVALID")))
            .containsExactlyInAnyOrder("code:INVALID_FORMAT", "name:REQUIRED", "iconCode:UNSUPPORTED_VALUE")
        assertThat(stored(code)).isNull()
    }

    @Test
    @DisplayName("name·sortOrder·active의 형식이 틀리면 fieldErrors 없는 VALIDATION_FAILED이고, TAXONOMY_INVALID보다 먼저다")
    fun rejectsMalformedFields() {
        val code = uniqueCode()
        listOf(
            """{"code":"$code","iconCode":"coffee"}""",
            """{"code":"$code","name":null,"iconCode":"coffee"}""",
            """{"code":"$code","name":123,"iconCode":"coffee"}""",
            """{"code":"$code","name":"카페","iconCode":"coffee","sortOrder":null}""",
            """{"code":"$code","name":"카페","iconCode":"coffee","sortOrder":"1"}""",
            """{"code":"$code","name":"카페","iconCode":"coffee","sortOrder":1.5}""",
            """{"code":"$code","name":"카페","iconCode":"coffee","sortOrder":2147483648}""",
            """{"code":"$code","name":"카페","iconCode":"coffee","active":null}""",
            """{"code":"$code","name":"카페","iconCode":"coffee","active":"true"}""",
            """{"code":"$code","name":"카페","iconCode":"coffee","active":1}""",
            // 형식 오류와 업무 검증 오류가 함께 있으면 형식 오류만 알린다.
            """{"code":"Bad","name":"   ","iconCode":"heart","active":null}""",
            """{"code":"Bad","name":"카페"}""",
            """{"name":"카페","iconCode":"heart"}""",
        ).forEach { body ->
            assertThat(api.fieldErrors(createError(body, 400, "VALIDATION_FAILED"))).`as`(body).isEmpty()
        }
        listOf("", "[]", "\"cafe\"", "{").forEach { body -> createError(body, 400, "VALIDATION_FAILED") }
        assertThat(stored(code)).isNull()
    }

    @Test
    @DisplayName("name은 정리한 뒤 1~50 코드 포인트다. 비면 REQUIRED, 넘으면 TOO_LONG, 저장할 수 없는 문자는 INVALID_FORMAT이다")
    fun validatesName() {
        val code = uniqueCode()
        runBlocking { taxonomy.createCategory(code = code, name = "기존") }
        // 짝이 없는 서로게이트와 널 문자는 JSON 이스케이프로 보낸다.
        mapOf(
            "" to "REQUIRED",
            " \\t\\n " to "REQUIRED",
            "가".repeat(51) to "TOO_LONG",
            "😀".repeat(51) to "TOO_LONG",
            "이\\u0000름" to "INVALID_FORMAT",
            "이\\ud800름" to "INVALID_FORMAT",
        ).forEach { (name, reason) ->
            val created = createError("""{"code":"${uniqueCode()}","name":"$name","iconCode":"coffee"}""", 400, "TAXONOMY_INVALID")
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
    @DisplayName("설명은 등록·수정에서 저장하고, 생략하면 유지하며, null이나 빈 문자열이면 비운다")
    fun storesDescription() {
        val code = uniqueCode()
        val created = create("""{"code":"$code","name":"카페","iconCode":"coffee","description":" 음료를 파는 곳 "}""")
        assertThat(created["description"].asString()).isEqualTo("음료를 파는 곳")
        assertThat(update(code, """{"name":"찻집"}""")["description"].asString()).isEqualTo("음료를 파는 곳")
        assertThat(allItems().getValue(code)["description"].asString()).isEqualTo("음료를 파는 곳")

        listOf("null", "\"  \"").forEach { empty ->
            update(code, """{"description":"다시 채움"}""")
            assertThat(stored(code)!!.description).isEqualTo("다시 채움")
            assertThat(update(code, """{"description":$empty}""")["description"].isNull).`as`(empty).isTrue()
            assertThat(stored(code)!!.description).isNull()
        }
        val omitted = uniqueCode()
        assertThat(create("""{"code":"$omitted","name":"카페","iconCode":"coffee"}""")["description"].isNull).isTrue()

        assertThat(api.fieldErrors(updateError(code, """{"description":1}""", 400, "VALIDATION_FAILED"))).isEmpty()
        val tooLong = """{"code":"${uniqueCode()}","name":"카페","iconCode":"coffee","description":"${"가".repeat(501)}"}"""
        assertThat(api.fieldErrors(createError(tooLong, 400, "TAXONOMY_INVALID"))).containsExactly("description:TOO_LONG")
    }

    @Test
    @DisplayName("수정은 보낸 필드만 바꾸고 생략한 필드는 유지하며, 갱신된 카테고리와 사용 장소 수를 돌려준다")
    fun updatesOnlyGivenFields() {
        val code = uniqueCode()
        runBlocking {
            val id = taxonomy.createCategory(code = code, name = "카페", iconCode = "coffee", sortOrder = 3)
            taxonomy.assignCategory(taxonomy.createPlace(), id, primary = true)
        }
        val createdAt = stored(code)!!.createdAt

        assertCategory(update(code, """{"name":" 카페·디저트 "}"""), code, "카페·디저트", true, 3, "coffee", 1, 1)
        assertCategory(update(code, """{"iconCode":"palette","sortOrder":7}"""), code, "카페·디저트", true, 7, "palette", 1, 1)
        assertCategory(update(code, "{}"), code, "카페·디저트", true, 7, "palette", 1, 1)

        val stored = stored(code)!!
        assertThat(stored.name).isEqualTo("카페·디저트")
        assertThat(stored.iconCode).isEqualTo("palette")
        assertThat(stored.sortOrder).isEqualTo(7)
        assertThat(stored.updatedAt).isAfter(createdAt)
    }

    @Test
    @DisplayName("대표로 쓰는 장소가 있으면 비활성화는 409 CATEGORY_STILL_PRIMARY와 affectedPlaceCount이고 아무것도 바꾸지 않는다")
    fun rejectsDeactivatingPrimaryCategory() {
        val code = uniqueCode()
        runBlocking {
            val id = taxonomy.createCategory(code = code, name = "카페")
            taxonomy.assignCategory(taxonomy.createPlace(), id, primary = true)
            taxonomy.assignCategory(taxonomy.createPlace("CLOSED"), id, primary = true)
            taxonomy.assignCategory(taxonomy.createPlace(), id, primary = false)
        }

        val error = updateError(code, """{"active":false,"name":"바뀌면 안 됨"}""", 409, "CATEGORY_STILL_PRIMARY")

        assertThat(error["details"]["affectedPlaceCount"].asInt()).isEqualTo(2)
        assertThat(stored(code)!!.active).isTrue()
        assertThat(stored(code)!!.name).isEqualTo("카페")
        // 활성 유지(active: true)나 active 생략은 대표 연결과 관계없이 처리한다.
        assertThat(update(code, """{"active":true}""")["active"].asBoolean()).isTrue()
    }

    @Test
    @DisplayName("일반 연결만 있으면 비활성화하고 기존 연결은 유지한다. 다시 활성화할 수 있다")
    fun deactivatesCategoryWithoutPrimaryPlaces() {
        val code = uniqueCode()
        runBlocking {
            val id = taxonomy.createCategory(code = code)
            taxonomy.assignCategory(taxonomy.createPlace(), id, primary = false)
        }

        assertCategory(update(code, """{"active":false}"""), code, "카테고리", false, 0, "coffee", 1, 0)
        assertThat(stored(code)!!.active).isFalse()
        assertCategory(update(code, """{"active":true}"""), code, "카테고리", true, 0, "coffee", 1, 0)
    }

    @Test
    @DisplayName("수정 경로의 형식이 틀리면 fieldErrors 없는 VALIDATION_FAILED, 형식이 맞고 없으면 404 NOT_FOUND다")
    fun rejectsInvalidPathCode() {
        listOf("Cafe", "a", "1cafe", "ca-fe", "a".repeat(33), "%20cafe").forEach { path ->
            assertThat(api.fieldErrors(updateError(path, """{"name":"카페"}""", 400, "VALIDATION_FAILED")))
                .`as`(path)
                .isEmpty()
        }
        updateError(uniqueCode(), """{"name":"카페"}""", 404, "NOT_FOUND")
    }

    @Test
    @DisplayName("수정 본문에서 null이나 타입이 틀린 값은 fieldErrors 없는 VALIDATION_FAILED, 지원하지 않는 iconCode 문자열은 TAXONOMY_INVALID다")
    fun rejectsInvalidUpdateBody() {
        val code = uniqueCode()
        runBlocking { taxonomy.createCategory(code = code, name = "카페") }

        listOf(
            """{"name":null}""",
            """{"name":1}""",
            """{"sortOrder":null}""",
            """{"sortOrder":"1"}""",
            """{"active":null}""",
            """{"active":"false"}""",
            """{"iconCode":null}""",
            """{"iconCode":1}""",
        ).forEach { body -> assertThat(api.fieldErrors(updateError(code, body, 400, "VALIDATION_FAILED"))).`as`(body).isEmpty() }
        assertThat(api.fieldErrors(updateError(code, """{"iconCode":"heart"}""", 400, "TAXONOMY_INVALID")))
            .containsExactly("iconCode:UNSUPPORTED_VALUE")
        assertThat(stored(code)!!.name).isEqualTo("카페")
    }

    // 권한을 대상 존재보다 먼저 봐서, 권한 없는 관리자에게 코드가 있는지가 403과 404의 차이로 드러나지 않는다.
    @Test
    @DisplayName("SUPERADMIN이 아니면(OWNER만 가진 관리자 포함) 목록·등록·수정이 대상이 있든 없든 403 FORBIDDEN이고 바꾸지 않는다")
    fun withoutSuperadminIsForbidden() {
        val existing = uniqueCode()
        runBlocking { taxonomy.createCategory(code = existing, name = "카페") }
        val noRole = admins.sessionOf(runBlocking { admins.createAdmin(activeRoles = emptySet()) }.id)
        val owner = runBlocking { admins.activeOwner() }.id
        val newCode = uniqueCode()

        listOf(noRole).plus(ownerIfOnlyOwner(owner)).forEach { token ->
            api.error(403, "FORBIDDEN", HttpMethod.GET, "/api/v1/place-categories", token)
            api.error(
                403,
                "FORBIDDEN",
                HttpMethod.POST,
                "/api/v1/place-categories",
                token,
                """{"code":"$newCode","name":"카페","iconCode":"coffee"}""",
            )
            api.error(403, "FORBIDDEN", HttpMethod.PATCH, "/api/v1/place-categories/$existing", token, """{"name":"바꿈"}""")
            api.error(403, "FORBIDDEN", HttpMethod.PATCH, "/api/v1/place-categories/${uniqueCode()}", token, """{"name":"바꿈"}""")
        }
        assertThat(stored(newCode)).isNull()
        assertThat(stored(existing)!!.name).isEqualTo("카페")
    }

    @Test
    @DisplayName("Origin이 없으면 등록과 수정은 403 FORBIDDEN이다")
    fun stateChangesRequireOrigin() {
        val code = uniqueCode()
        runBlocking { taxonomy.createCategory(code = code) }

        api
            .call(
                HttpMethod.POST,
                "/api/v1/place-categories",
                superadminToken,
                """{"code":"${uniqueCode()}","name":"카페","iconCode":"coffee"}""",
                null,
            ).expectStatus()
            .isForbidden
        api
            .call(HttpMethod.PATCH, "/api/v1/place-categories/$code", superadminToken, """{"name":"바꿈"}""", null)
            .expectStatus()
            .isForbidden
        assertThat(stored(code)!!.name).isEqualTo("카테고리")
    }

    @Test
    @DisplayName("limit가 범위 밖이면 VALIDATION_FAILED, 잘못되거나 다른 관리자·다른 목록의 커서는 INVALID_CURSOR다")
    fun rejectsInvalidPageInput() {
        runBlocking { repeat(2) { taxonomy.createCategory() } }
        runBlocking { repeat(2) { taxonomy.createLabel() } }
        val cursor = api.success(200, HttpMethod.GET, "/api/v1/place-categories?limit=1", superadminToken)["nextCursor"].asString()
        val labelCursor = api.success(200, HttpMethod.GET, "/api/v1/place-labels?limit=1", superadminToken)["nextCursor"].asString()
        val otherToken = admins.sessionOf(runBlocking { admins.createAdmin() }.id)

        listOf("0", "101", "1.5", "x").forEach { limit ->
            api.error(400, "VALIDATION_FAILED", HttpMethod.GET, "/api/v1/place-categories?limit=$limit", superadminToken)
        }
        listOf(
            "garbage" to superadminToken,
            cursor to otherToken,
            labelCursor to superadminToken,
        ).forEach { (value, token) ->
            api.error(400, "INVALID_CURSOR", HttpMethod.GET, "/api/v1/place-categories?cursor=${api.encode(value)}", token)
        }
        // 같은 관리자·같은 목록의 커서는 limit을 바꿔도 이어 읽는다.
        api.success(200, HttpMethod.GET, "/api/v1/place-categories?limit=5&cursor=${api.encode(cursor)}", superadminToken)
    }

    private fun allItems(): Map<String, JsonNode> {
        val items = mutableMapOf<String, JsonNode>()
        var cursor: String? = null
        do {
            val page =
                api.success(
                    200,
                    HttpMethod.GET,
                    "/api/v1/place-categories?limit=100" + (cursor?.let { "&cursor=${api.encode(it)}" } ?: ""),
                    superadminToken,
                )
            (0 until page["items"].size()).forEach { items[page["items"][it]["code"].asString()] = page["items"][it] }
            cursor = page["nextCursor"].takeUnless { it.isNull }?.asString()
        } while (cursor != null)
        return items
    }

    /** 공유 OWNER 계정은 다른 테스트에서 SUPERADMIN을 받았을 수 있다. OWNER만 가진 경우에만 권한 없음 확인에 쓴다. */
    private fun ownerIfOnlyOwner(ownerId: UUID): List<String> {
        val active = runBlocking { admins.roleAssignmentsOf(ownerId) }.filter { it.revokedAt == null }.map { it.roleCode }
        return if (active == listOf(AdminRole.OWNER.name)) listOf(admins.sessionOf(ownerId)) else emptyList()
    }

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun database(registry: DynamicPropertyRegistry) = PostgresTestDatabase.registerR2dbc(registry)
    }
}
