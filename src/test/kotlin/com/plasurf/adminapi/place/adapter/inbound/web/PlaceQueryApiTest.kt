package com.plasurf.adminapi.place.adapter.inbound.web

import com.plasurf.adminapi.place.application.port.inbound.PlaceFilter
import com.plasurf.adminapi.place.application.port.outbound.LoadPlacesPort
import com.plasurf.adminapi.place.application.port.outbound.SignPlacePhotoUrlsPort
import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.shared.persistence.TransactionPort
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
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.r2dbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.r2dbc.transactions.suspendTransaction
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.http.HttpMethod
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ObjectNode
import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.util.Base64
import java.util.UUID

// 장소 검색과 상세를 실제 PostgreSQL(plasurf-infra 마이그레이션 적용)로 확인한다.
// plasurf-docs design/api/admin.md "관리할 장소 검색", "관리용 장소 상세 조회", design/api/places-and-records.md "장소 응답 형식"
// 테스트끼리 DB를 함께 쓰므로 이름에 테스트마다 다른 표시를 넣고 그것으로 찾는다.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(PlaceQueryApiTest.SignerConfig::class)
class PlaceQueryApiTest {
    @LocalServerPort
    private var port: Int = 0

    @Autowired
    private lateinit var jsonMapper: JsonMapper

    @Autowired
    private lateinit var transactions: TransactionPort

    @Autowired
    private lateinit var loadPlaces: LoadPlacesPort

    private val admins by lazy { AdminFixtures() }
    private val taxonomy by lazy { TaxonomyFixtures() }
    private val places by lazy { PlaceFixtures() }
    private val api by lazy { TaxonomyApiClient(port, jsonMapper) }
    private val mark = uniqueCode()

    private val superadminToken by lazy { tokenOf(AdminRole.SUPERADMIN) }

    private fun tokenOf(vararg roles: AdminRole) = admins.sessionOf(runBlocking { admins.createAdmin(activeRoles = roles.toSet()) }.id)

    private fun uri(vararg conditions: Pair<String, String>) =
        "/api/v1/places" + conditions.joinToString("&", prefix = "?") { (name, value) -> "$name=${api.encode(value)}" }

    private fun search(vararg conditions: Pair<String, String>) = api.success(200, HttpMethod.GET, uri(*conditions), superadminToken)

    private fun names(page: JsonNode) = page["items"].toList().map { it["name"].asString() }

    private fun create(place: NewPlace) = runBlocking { places.create(place) }

    @Test
    @DisplayName("이름의 코드 포인트 순, 같으면 ID 순으로 정렬하고 커서로 빠짐없이 이어 읽는다")
    fun ordersByNameThenId() {
        // 기본 정렬 규칙은 _와 대소문자를 다르게 다루지만 코드 포인트 순서는 'B' < '_' < 'a' < '가'다.
        val same = List(3) { UUID.randomUUID() }.sortedBy { it.toString() }
        listOf("가", "a", "_", "B").forEach { create(NewPlace("$mark$it")) }
        same.reversed().forEach { create(NewPlace("${mark}a", id = it)) }

        val whole = search("q" to mark, "limit" to "100")
        assertThat(names(whole)).containsExactly("${mark}B", "${mark}_", "${mark}a", "${mark}a", "${mark}a", "${mark}a", "${mark}가")
        val expected = whole["items"].toList().map { it["id"].asString() }
        assertThat(expected.filter { id -> same.any { it.toString() == id } }).containsExactlyElementsOf(same.map { it.toString() })

        listOf("1", "2", "3").forEach { limit ->
            val ids = mutableListOf<String>()
            var cursor: String? = null
            do {
                val page = search(*listOfNotNull("q" to mark, "limit" to limit, cursor?.let { "cursor" to it }).toTypedArray())
                ids += page["items"].toList().map { it["id"].asString() }
                cursor = page["nextCursor"].takeUnless { it.isNull }?.asString()
            } while (cursor != null)
            assertThat(ids).`as`("limit=$limit").containsExactlyElementsOf(expected)
        }
    }

    // 이름 인덱스가 (name, id)라 인덱스로 읽으면 정렬에 ID가 없어도 ID 순으로 나온다. 인덱스를 끄고 직접 정렬하게 한다.
    @Test
    @DisplayName("이름이 같은 장소는 인덱스를 쓰지 않는 실행 계획에서도 ID 순이다")
    fun ordersByIdWithoutIndex() {
        val ids = List(5) { UUID.randomUUID() }.sortedBy { it.toString() }
        ids.reversed().forEach { create(NewPlace(mark, id = it)) }

        val found =
            runBlocking {
                transactions.inTransaction {
                    listOf("enable_indexscan", "enable_indexonlyscan", "enable_bitmapscan").forEach {
                        TransactionManager.current().exec("SET LOCAL $it = off")
                    }
                    loadPlaces.findPage(PlaceFilter(mark, null, null), after = null, count = 10)
                }
            }

        assertThat(found.map { it.id }).containsExactlyElementsOf(ids)
    }

    @Test
    @DisplayName("검색어는 이름이나 도로명주소의 부분 일치이고, 영문 대소문자를 구분하지 않으며 %와 _는 글자 그대로 비교한다")
    fun matchesTextLiterally() {
        create(NewPlace("$mark 100% Cafe_A"))
        create(NewPlace("$mark 100점 CafeXA"))
        create(NewPlace("다른 이름 $mark", roadAddress = "서울 $mark 테헤란로 1", lotAddress = "$mark 지번동"))
        create(NewPlace("주소만", roadAddress = "부산 $mark 해운대로 2"))

        assertThat(names(search("q" to "$mark 100%"))).containsExactly("$mark 100% Cafe_A")
        assertThat(names(search("q" to "${mark.uppercase()} 100% cAFE_a"))).containsExactly("$mark 100% Cafe_A")
        assertThat(names(search("q" to "$mark 테헤란로"))).containsExactly("다른 이름 $mark")
        assertThat(names(search("q" to "$mark 해운대로"))).containsExactly("주소만")
        assertThat(names(search("q" to "$mark 지번동"))).isEmpty()
        assertThat(names(search("q" to "$mark\\"))).isEmpty()
    }

    @Test
    @DisplayName("검색어의 앞뒤 공백을 지우고, 검색어와 저장된 이름을 모두 NFC로 비교하며, 공백뿐이면 조건을 적용하지 않는다")
    fun normalizesText() {
        val decomposed = Normalizer.normalize("$mark 카페", Normalizer.Form.NFD)
        create(NewPlace(decomposed))

        listOf("$mark 카페", "  $mark 카페\n", decomposed).forEach { q ->
            assertThat(names(search("q" to q))).`as`(q).containsExactly(decomposed)
        }
        assertThat(search("q" to " \t", "limit" to "1")["items"].size()).isEqualTo(1)
        // 정리한 검색어가 같으면 같은 조건이라 커서를 이어 쓸 수 있다.
        create(NewPlace("$mark 카페 2"))
        val cursor = search("q" to "$mark 카페", "limit" to "1")["nextCursor"].asString()
        assertThat(search("q" to " $mark 카페 ", "limit" to "1", "cursor" to cursor)["items"].size()).isEqualTo(1)
    }

    @Test
    @DisplayName("이름은 검색어와 저장된 이름의 공백을 모두 지우고 비교하고, 응답과 정렬에는 저장된 이름을 쓴다")
    fun ignoresSpacesInNames() {
        val joined = "${mark}전주식당"
        val spaced = "$mark 전주 식당"
        listOf(joined, spaced).forEach { create(NewPlace(it)) }

        listOf(joined, spaced, "$mark\u3000전 주\t식\u00a0당").forEach { q ->
            assertThat(names(search("q" to q))).`as`(q).containsExactly(spaced, joined)
        }
        val first = search("q" to joined, "limit" to "1")
        assertThat(names(first)).containsExactly(spaced)
        assertThat(names(search("q" to joined, "limit" to "1", "cursor" to first["nextCursor"].asString()))).containsExactly(joined)
    }

    @Test
    @DisplayName("이름에서 지우는 공백은 유니코드 White_Space 전체이고, 공백이 아닌 보이지 않는 문자는 지우지 않는다")
    fun removesEveryWhiteSpace() {
        val whiteSpaces = (0..0xFFFF).map { it.toChar() }.filter { Regex("\\p{IsWhite_Space}").matches(it.toString()) }
        assertThat(whiteSpaces).hasSize(25)
        val name = "$mark${whiteSpaces.joinToString("가", prefix = "가", postfix = "가")}"
        create(NewPlace(name))
        create(NewPlace("${mark}나\u200b나"))

        assertThat(names(search("q" to mark + "가".repeat(26)))).containsExactly(name)
        assertThat(names(search("q" to "${mark}나나"))).isEmpty()
    }

    @Test
    @DisplayName("이름은 영문이 아닌 글자의 대소문자도 구분하지 않는다")
    fun ignoresCaseOfEveryLetterInNames() {
        create(NewPlace("$mark CAFÉ Ж"))
        // 그리스 문자 시그마는 소문자가 둘(σ, 단어 끝의 ς)이라 소문자로 바꾸기만 하면 서로 다르다.
        create(NewPlace("$mark ΟΔΟΣ"))
        create(NewPlace("$mark οδος"))

        assertThat(names(search("q" to "${mark}café ж"))).containsExactly("$mark CAFÉ Ж")
        listOf("ΟΔΟΣ", "οδοσ", "οδος").forEach { q ->
            assertThat(names(search("q" to mark + q))).`as`(q).containsExactly("$mark ΟΔΟΣ", "$mark οδος")
        }
    }

    @Test
    @DisplayName("도로명주소는 검색어의 내부 공백까지 같아야 찾는다")
    fun keepsSpacesInAddresses() {
        create(NewPlace("주소만", roadAddress = "서울 $mark 테헤란로 1"))

        assertThat(names(search("q" to "$mark 테헤란로"))).containsExactly("주소만")
        assertThat(names(search("q" to "${mark}테헤란로"))).isEmpty()
        assertThat(names(search("q" to "$mark  테헤란로"))).isEmpty()
    }

    // 줄바꿈 없는 공백은 앞뒤 공백 제거에서 남으므로 검색어가 있는 요청이고, 이름 비교에서는 빈 검색어가 된다.
    @Test
    @DisplayName("공백을 지운 검색어가 비면 이름은 비교하지 않고 도로명주소만 찾는다")
    fun skipsNameWhenOnlySpacesRemain() {
        create(NewPlace("$mark\u00a0이름"))
        create(NewPlace("$mark 주소", roadAddress = "서울\u00a0$mark"))

        assertThat(names(search("q" to "\u00a0", "limit" to "50"))).contains("$mark 주소").doesNotContain("$mark\u00a0이름")
    }

    @Test
    @DisplayName("영업 상태를 생략하면 휴업·폐업도 포함하고, 영업 상태와 대표 카테고리 조건은 함께 적용한다")
    fun filters() {
        val (cafe, bar) = listOf(uniqueCode(), uniqueCode())
        runBlocking {
            val cafeId = taxonomy.createCategory(code = cafe)
            val barId = taxonomy.createCategory(code = bar)
            places.create(NewPlace("${mark}1"), cafeId)
            places.create(NewPlace("${mark}2", businessStatus = "TEMPORARILY_CLOSED"), cafeId)
            // cafe는 일반 카테고리로만 붙어 있어 대표 카테고리 조건에 걸리지 않는다.
            taxonomy.assignCategory(places.create(NewPlace("${mark}3", businessStatus = "CLOSED"), barId), cafeId, primary = false)
        }

        assertThat(names(search("q" to mark))).containsExactly("${mark}1", "${mark}2", "${mark}3")
        assertThat(names(search("q" to mark, "businessStatus" to "closed"))).containsExactly("${mark}3")
        assertThat(names(search("primaryCategoryCode" to cafe))).containsExactly("${mark}1", "${mark}2")
        assertThat(names(search("primaryCategoryCode" to cafe, "businessStatus" to "temporarilyClosed"))).containsExactly("${mark}2")
        assertThat(names(search("primaryCategoryCode" to uniqueCode()))).isEmpty()
    }

    @Test
    @DisplayName("목록 항목은 계약의 필드를 모두 담고, 없는 값은 null이며, photo는 첫 번째 사진이다")
    fun summaryShape() {
        val category = uniqueCode()
        val verifiedAt = Instant.parse("2026-11-01T02:03:04Z")
        runBlocking {
            val full =
                places.create(
                    NewPlace(
                        "${mark}1",
                        roadAddress = "도로명",
                        lotAddress = "지번",
                        sido = "서울특별시",
                        businessStatus = "TEMPORARILY_CLOSED",
                        businessStatusSource = "전화",
                        businessStatusVerifiedAt = verifiedAt,
                        latitude = 33.25,
                        longitude = 126.5,
                    ),
                    taxonomy.createCategory(code = category, name = "카페", iconCode = "coffee"),
                )
            places.addPhoto(full, 2, "$mark/second")
            places.addPhoto(full, 1, "$mark/first")
            places.create(NewPlace("${mark}2"))
        }

        val (full, empty) = search("q" to mark)["items"].toList()
        assertThat(full.propertyNames().asSequence().toSet()).isEqualTo(SUMMARY_FIELDS)
        assertThat(full["roadAddress"].asString()).isEqualTo("도로명")
        assertThat(full["lotAddress"].asString()).isEqualTo("지번")
        assertThat(full["region"].toString()).isEqualTo("""{"sido":"서울특별시","sigungu":null,"eupmyeondong":null}""")
        assertThat(full["position"].toString()).isEqualTo("""{"latitude":33.25,"longitude":126.5}""")
        assertThat(full["primaryCategory"].toString()).isEqualTo("""{"code":"$category","name":"카페","iconCode":"coffee"}""")
        assertThat(full["businessStatus"].asString()).isEqualTo("temporarilyClosed")
        assertThat(full["businessStatusVerifiedAt"].asString()).isEqualTo(verifiedAt.toString())
        assertThat(full["photo"].toString()).isEqualTo("""{"url":"https://signed.test/$mark/first"}""")
        assertThat(empty.propertyNames().asSequence().toSet()).isEqualTo(SUMMARY_FIELDS)
        listOf("roadAddress", "lotAddress", "region", "businessStatusVerifiedAt", "photo").forEach {
            assertThat(empty[it].isNull).`as`(it).isTrue()
        }
    }

    @Test
    @DisplayName("상세는 폐업 장소도 조회하고, 비활성 분류를 포함한 카테고리·레이블·사진을 정한 순서로, 편집 버전과 확인 정보를 함께 돌려준다")
    fun detailShape() {
        val (first, second, third) = listOf(uniqueCode("_a"), uniqueCode("_b"), uniqueCode("_c"))
        val labels = listOf(uniqueCode(), uniqueCode()).sorted()
        val photos =
            runBlocking {
                val id =
                    places.create(
                        NewPlace(
                            mark,
                            id = PLACE_ID,
                            description = "소개",
                            businessStatus = "CLOSED",
                            businessStatusSource = "현장",
                            businessStatusVerifiedAt = Instant.parse("2026-11-01T00:00:00Z"),
                            locationDetail = "2층",
                            openedOn = LocalDate.of(2020, 2, 29),
                            openingSource = "간판",
                            version = 7,
                        ),
                        taxonomy.createCategory(code = third, sortOrder = 30),
                    )
                taxonomy.assignCategory(id, taxonomy.createCategory(code = second, sortOrder = 20, active = false), primary = false)
                taxonomy.assignCategory(id, taxonomy.createCategory(code = first, sortOrder = 10), primary = false)
                labels.reversed().forEach { taxonomy.assignLabel(id, taxonomy.createLabel(code = it, active = it != labels[0])) }
                val last = places.addPhoto(id, 2, "$mark/2")
                listOf(places.addPhoto(id, 1, "$mark/1", source = "운영자 촬영"), last)
            }

        val body = api.success(200, HttpMethod.GET, "/api/v1/places/$PLACE_ID", superadminToken)
        assertThat(body.propertyNames().asSequence().toSet()).containsExactlyInAnyOrder(
            "place",
            "version",
            "updatedAt",
            "businessStatusSource",
            "businessStatusVerifiedAt",
            "openedOn",
            "openingSource",
        )
        assertThat(body["version"].isString).isTrue()
        assertThat(body["version"].asString()).isEqualTo("7")
        assertThat(body["updatedAt"].asString()).isEqualTo("2026-12-01T00:00:00Z")
        assertThat(body["businessStatusSource"].asString()).isEqualTo("현장")
        assertThat(body["businessStatusVerifiedAt"].asString()).isEqualTo("2026-11-01T00:00:00Z")
        assertThat(body["openedOn"].asString()).isEqualTo("2020-02-29")
        assertThat(body["openingSource"].asString()).isEqualTo("간판")
        val place = body["place"]
        assertThat(place.propertyNames().asSequence().toSet())
            .isEqualTo(
                SUMMARY_FIELDS - "businessStatusVerifiedAt" + setOf("description", "locationDetail", "categories", "labels", "photos"),
            )
        assertThat(place["description"].asString()).isEqualTo("소개")
        assertThat(place["locationDetail"].asString()).isEqualTo("2층")
        assertThat(place["businessStatus"].asString()).isEqualTo("closed")
        assertThat(place["primaryCategory"]["code"].asString()).isEqualTo(third)
        assertThat(place["categories"].toList().map { it["code"].asString() }).containsExactly(first, second, third)
        assertThat(place["categories"][0].propertyNames().asSequence().toSet()).containsExactlyInAnyOrder("code", "name", "iconCode")
        assertThat(place["labels"].toList().map { it["code"].asString() }).containsExactlyElementsOf(labels)
        assertThat(place["labels"][0].propertyNames().asSequence().toSet()).containsExactlyInAnyOrder("code", "name")
        assertThat(place["photo"].toString()).isEqualTo("""{"url":"https://signed.test/$mark/1"}""")
        assertThat(place["photos"].toString()).isEqualTo(
            """[{"id":"${photos[0]}","url":"https://signed.test/$mark/1","source":"운영자 촬영"},""" +
                """{"id":"${photos[1]}","url":"https://signed.test/$mark/2","source":null}]""",
        )
    }

    @Test
    @DisplayName("사진이 연결된 장소를 photos 없이 수정하면 사진을 그대로 두고 URL과 함께 돌려준다")
    fun updatesPlaceKeepingPhotos() {
        val id = create(NewPlace(mark))
        val photo = runBlocking { places.addPhoto(id, 1, "$mark/1") }
        val uri = "/api/v1/places/$id"

        val updated = api.success(200, HttpMethod.PATCH, uri, superadminToken, """{"expectedVersion":"1","description":"새 소개"}""")
        assertThat(updated["version"].asString()).isEqualTo("2")
        assertThat(updated["place"]["description"].asString()).isEqualTo("새 소개")
        assertThat(updated["place"]["photos"].toString())
            .isEqualTo("""[{"id":"$photo","url":"https://signed.test/$mark/1","source":null}]""")

        assertThat(api.success(200, HttpMethod.GET, uri, superadminToken)).isEqualTo(updated)
    }

    @Test
    @DisplayName("상세의 없는 값은 null이고 레이블·사진이 없으면 빈 배열이다")
    fun detailWithoutOptionalValues() {
        val body = api.success(200, HttpMethod.GET, "/api/v1/places/${create(NewPlace(mark))}", superadminToken)

        listOf("businessStatusSource", "businessStatusVerifiedAt", "openedOn", "openingSource").forEach {
            assertThat(body[it].isNull).`as`(it).isTrue()
        }
        listOf("description", "locationDetail", "photo", "region").forEach { assertThat(body["place"][it].isNull).`as`(it).isTrue() }
        assertThat(body["place"]["labels"].toString()).isEqualTo("[]")
        assertThat(body["place"]["photos"].toString()).isEqualTo("[]")
    }

    // 옛 연결과 새 버전이 함께 나가면, 그 버전으로 보낸 수정이 충돌 없이 다른 관리자의 변경을 되돌린다.
    // places를 잠가 조회를 장소 행에서 멈춘다. 연결을 장소 행보다 먼저 읽으면 이미 읽은 옛 연결이 새 버전과 짝지어진다.
    @Test
    @DisplayName("상세를 읽는 사이 장소가 수정돼도 수정 전 분류·사진을 수정 후 버전과 함께 돌려주지 않는다")
    fun doesNotPairNewVersionWithOldLinks() {
        val (added, label) = listOf(uniqueCode(), uniqueCode())
        val token = superadminToken
        val body =
            runBlocking {
                val id = places.create(NewPlace(mark))
                val categoryId = taxonomy.createCategory(code = added)
                val labelId = taxonomy.createLabel(code = label)
                suspendTransaction(db = PostgresTestDatabase.owner) {
                    exec("LOCK TABLE places IN ACCESS EXCLUSIVE MODE")
                    val reading =
                        this@runBlocking.async(Dispatchers.IO) { api.success(200, HttpMethod.GET, "/api/v1/places/$id", token) }
                    awaitBlockedByThisTransaction(reading)
                    exec("UPDATE places SET edit_version = 2 WHERE id = '$id'")
                    exec("INSERT INTO place_category_assignments (place_id, category_id, is_primary) VALUES ('$id', '$categoryId', false)")
                    exec("INSERT INTO place_label_assignments (place_id, label_id) VALUES ('$id', '$labelId')")
                    exec(
                        "INSERT INTO place_photos (id, place_id, position, storage_key, created_at) " +
                            "VALUES (gen_random_uuid(), '$id', 1, '$mark', now())",
                    )
                    reading
                }.await()
            }

        assertThat(body["version"].asString()).isEqualTo("2")
        assertThat(body["place"]["categories"].toList().map { it["code"].asString() }).contains(added)
        assertThat(body["place"]["labels"].toList().map { it["code"].asString() }).containsExactly(label)
        assertThat(body["place"]["photos"].size()).isEqualTo(1)
    }

    // 카테고리 연결을 잠가 조회를 장소 행을 읽은 뒤에 멈춘다. 버전이 1이면 장소 행을 수정 전에 읽은 것이다.
    @Test
    @DisplayName("장소 행을 읽은 뒤 대표 카테고리가 교체돼도 응답의 대표는 카테고리 목록에 있다")
    fun primaryCategoryIsAlwaysListed() {
        val (old, new) = listOf(uniqueCode(), uniqueCode())
        val token = superadminToken
        val body =
            runBlocking {
                val id = places.create(NewPlace(mark), taxonomy.createCategory(code = old))
                val newId = taxonomy.createCategory(code = new)
                suspendTransaction(db = PostgresTestDatabase.owner) {
                    exec("LOCK TABLE place_category_assignments IN ACCESS EXCLUSIVE MODE")
                    val reading = this@runBlocking.async(Dispatchers.IO) { api.success(200, HttpMethod.GET, "/api/v1/places/$id", token) }
                    awaitBlockedByThisTransaction(reading)
                    exec("UPDATE places SET edit_version = 2 WHERE id = '$id'")
                    exec("DELETE FROM place_category_assignments WHERE place_id = '$id'")
                    exec("INSERT INTO place_category_assignments (place_id, category_id, is_primary) VALUES ('$id', '$newId', true)")
                    reading
                }.await()
            }

        assertThat(body["version"].asString()).isEqualTo("1")
        assertThat(body["place"]["primaryCategory"]["code"].asString()).isEqualTo(new)
        assertThat(body["place"]["categories"].toList().map { it["code"].asString() }).containsExactly(new)
    }

    @Test
    @DisplayName("SUPERADMIN이 아니면 장소가 있는지 알려 주지 않고 403이고, 없는 장소는 404다")
    fun checksPermissionBeforeExistence() {
        val noRoleToken = tokenOf()
        listOf("/api/v1/places", "/api/v1/places/${UUID.randomUUID()}").forEach {
            api.error(403, "FORBIDDEN", HttpMethod.GET, it, noRoleToken)
        }
        api.error(404, "NOT_FOUND", HttpMethod.GET, "/api/v1/places/${UUID.randomUUID()}", superadminToken)
    }

    @Test
    @DisplayName("조회 조건 형식이 틀리면 400 VALIDATION_FAILED다")
    fun rejectsInvalidConditions() {
        listOf(
            "businessStatus" to "OPERATING",
            "businessStatus" to "",
            "primaryCategoryCode" to "Cafe",
            "primaryCategoryCode" to "",
            "q" to "$mark\u0000",
            "limit" to "0",
            "limit" to "101",
        ).forEach { api.error(400, "VALIDATION_FAILED", HttpMethod.GET, uri(it), superadminToken) }
    }

    @Test
    @DisplayName("조회 조건이나 관리자가 달라진 커서와 해석할 수 없는 커서는 400 INVALID_CURSOR다")
    fun rejectsForeignCursor() {
        repeat(2) { create(NewPlace("$mark$it")) }
        val cursor = "cursor" to search("q" to mark, "limit" to "1")["nextCursor"].asString()

        listOf(
            uri(cursor),
            uri("q" to "${mark}0", cursor),
            uri("q" to mark, "businessStatus" to "operating", cursor),
            uri("q" to mark, "cursor" to "broken"),
        ).forEach { api.error(400, "INVALID_CURSOR", HttpMethod.GET, it, superadminToken) }
        api.error(400, "INVALID_CURSOR", HttpMethod.GET, uri("q" to mark, cursor), tokenOf(AdminRole.SUPERADMIN))
    }

    @Test
    @DisplayName("이름의 공백을 구분하던 때 발급한 커서는 검색어가 있으면 400 INVALID_CURSOR이고, 없으면 이어 쓴다")
    fun rejectsCursorOfOldNameRule() {
        repeat(2) { create(NewPlace("$mark$it")) }

        fun oldCursor(vararg conditions: Pair<String, String>): String {
            val issued = search(*conditions, "limit" to "1")["nextCursor"].asString()
            val envelope = jsonMapper.readTree(Base64.getUrlDecoder().decode(issued)) as ObjectNode
            val issuedFor = (envelope["c"] as ObjectNode).removeAll()
            conditions.forEach { (name, value) -> issuedFor.put(name, value) }
            return Base64.getUrlEncoder().withoutPadding().encodeToString(jsonMapper.writeValueAsBytes(envelope))
        }

        api.error(400, "INVALID_CURSOR", HttpMethod.GET, uri("q" to mark, "cursor" to oldCursor("q" to mark)), superadminToken)
        search("cursor" to oldCursor())
    }

    @TestConfiguration
    class SignerConfig {
        /** 객체 키를 알아볼 수 있는 주소로 바꾸는 가짜 서명. */
        @Bean
        @Primary
        fun placePhotoUrls() =
            object : SignPlacePhotoUrlsPort {
                override suspend fun urlsOf(storageKeys: Collection<String>) = storageKeys.associateWith { "https://signed.test/$it" }
            }
    }

    companion object {
        private val PLACE_ID: UUID = UUID.randomUUID()
        private val SUMMARY_FIELDS =
            setOf(
                "id",
                "name",
                "roadAddress",
                "lotAddress",
                "region",
                "position",
                "primaryCategory",
                "businessStatus",
                "photo",
                "businessStatusVerifiedAt",
            )

        @JvmStatic
        @DynamicPropertySource
        fun database(registry: DynamicPropertyRegistry) = PostgresTestDatabase.registerR2dbc(registry)
    }
}
