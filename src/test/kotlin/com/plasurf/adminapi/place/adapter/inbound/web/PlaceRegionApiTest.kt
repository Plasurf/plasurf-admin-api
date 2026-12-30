package com.plasurf.adminapi.place.adapter.inbound.web

import com.plasurf.adminapi.place.application.port.outbound.FindRegionPort
import com.plasurf.adminapi.place.domain.ConfirmedRegion
import com.plasurf.adminapi.place.domain.GeoPosition
import com.plasurf.adminapi.place.domain.PlaceRegion
import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.support.AdminFixtures
import com.plasurf.adminapi.support.PostgresTestDatabase
import com.plasurf.adminapi.support.TaxonomyFixtures
import com.plasurf.adminapi.support.TaxonomyFixtures.Companion.uniqueCode
import com.plasurf.adminapi.taxonomy.adapter.inbound.web.TaxonomyApiClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.statements.StatementType
import org.jetbrains.exposed.v1.r2dbc.transactions.suspendTransaction
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import org.springframework.http.HttpMethod
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.time.OffsetDateTime
import java.util.concurrent.CopyOnWriteArrayList

// 장소 등록·수정의 행정구역 확인을 실제 PostgreSQL로 확인한다. SGIS는 정해 둔 답으로 바꿔 끼운다.
// plasurf-docs design/external-integrations.md "장소 행정구역 조회", design/data-model.md places
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PlaceRegionApiTest {
    @LocalServerPort
    private var port: Int = 0

    @Autowired
    private lateinit var jsonMapper: JsonMapper

    @Autowired
    private lateinit var regions: ScriptedRegions

    private val api by lazy { TaxonomyApiClient(port, jsonMapper) }
    private val token by lazy {
        val admins = AdminFixtures()
        admins.sessionOf(runBlocking { admins.createAdmin(activeRoles = setOf(AdminRole.SUPERADMIN)) }.id)
    }
    private val category by lazy { uniqueCode().also { runBlocking { TaxonomyFixtures().createCategory(code = it) } } }

    @BeforeEach
    fun reset() {
        regions.asked.clear()
        regions.answer = { SEOGU }
    }

    private fun create(): JsonNode =
        api.success(
            201,
            HttpMethod.POST,
            "/api/v1/places",
            token,
            """{"name":"장소","position":{"latitude":36.343492,"longitude":127.392925},""" +
                """"categoryCodes":["$category"],"primaryCategoryCode":"$category"}""",
        )

    private fun patch(
        id: String,
        version: String,
        fields: String,
    ) = api.success(200, HttpMethod.PATCH, "/api/v1/places/$id", token, """{"expectedVersion":"$version",$fields}""")

    private fun get(id: String) = api.success(200, HttpMethod.GET, "/api/v1/places/$id", token)

    private fun JsonNode.id() = this["place"]["id"].asString()

    private fun JsonNode.regionName(): String? = this["place"]["region"].takeUnless { it.isNull }?.get("eupmyeondong")?.asString()

    private fun regionColumns(id: String): String =
        runBlocking {
            suspendTransaction(db = PostgresTestDatabase.owner) {
                exec(
                    "SELECT concat_ws(',', sido, sigungu, sigungu_code, eupmyeondong, legal_dong_code) FROM places WHERE id = '$id'",
                    explicitStatementType = StatementType.SELECT,
                ) { it.get(0, String::class.java)!! }!!.single()!!
            }
        }

    /** 관리자가 위치를 정한 시각과 수정 시각. */
    private fun locationAndUpdateTimes(id: String): Pair<Instant?, Instant> =
        runBlocking {
            suspendTransaction(db = PostgresTestDatabase.owner) {
                exec(
                    "SELECT admin_location_changed_at, updated_at FROM places WHERE id = '$id'",
                    explicitStatementType = StatementType.SELECT,
                ) { it.get(0, OffsetDateTime::class.java)?.toInstant() to it.get(1, OffsetDateTime::class.java)!!.toInstant() }!!.single()!!
            }
        }

    @Test
    @DisplayName("등록하면 좌표의 행정구역을 확인해 저장하고 응답에 담는다. 편집 버전과 수정 시각은 그대로고, 법정동코드는 채우지 않는다")
    fun confirmsOnCreate() {
        val created = create()

        assertThat(created["place"]["region"].toString()).isEqualTo("""{"sido":"대전광역시","sigungu":"서구","eupmyeondong":"탄방동"}""")
        assertThat(created["version"].asString()).isEqualTo("1")
        assertThat(regions.asked).containsExactly(GeoPosition(36.343492, 127.392925))
        assertThat(regionColumns(created.id())).isEqualTo("대전광역시,서구,25030,탄방동")
        assertThat(get(created.id())).isEqualTo(created)
    }

    @Test
    @DisplayName("확인하지 못해도 등록은 성공하고 행정구역은 비어 있다")
    fun createsWithoutRegion() {
        regions.answer = { null }

        val created = create()

        assertThat(created["place"]["region"].isNull).isTrue()
        assertThat(regionColumns(created.id())).isEmpty()
    }

    @Test
    @DisplayName("이름 없이 코드만 확인되면 코드는 저장하고 응답의 행정구역은 null이다")
    fun storesCodeWithoutNames() {
        regions.answer = { ConfirmedRegion(names = null, sigunguCode = "25030") }

        val created = create()

        assertThat(created["place"]["region"].isNull).isTrue()
        assertThat(regionColumns(created.id())).isEqualTo("25030")
    }

    @Test
    @DisplayName("좌표가 바뀐 수정만 다시 확인하고, 새 좌표를 확인하지 못하면 이전 행정구역을 남기지 않는다")
    fun confirmsOnMove() {
        val id = create().id()
        regions.asked.clear()

        patch(id, "1", """"name":"새 이름"""")
        patch(id, "2", """"position":{"latitude":36.343492,"longitude":127.392925}""")
        assertThat(regions.asked).isEmpty()

        regions.answer = { JUNGGU }
        val moved = patch(id, "2", """"position":{"latitude":37.5,"longitude":127.0}""")
        assertThat(moved.regionName()).isEqualTo("명동")
        assertThat(moved["version"].asString()).isEqualTo("3")
        assertThat(regionColumns(id)).isEqualTo("서울특별시,중구,11020,명동")

        regions.answer = { null }
        assertThat(patch(id, "3", """"position":{"latitude":37.6,"longitude":127.0}""").regionName()).isNull()
        assertThat(regionColumns(id)).isEmpty()
    }

    // plasurf-docs design/data-model.md `places`, design/external-integrations.md "관리자 등록·좌표 변경"
    @Test
    @DisplayName("위치를 정한 시각은 등록과 실제 좌표 변경에서만 저장 시각으로 기록하고, 다른 수정과 행정구역 저장에서는 그대로다")
    fun recordsWhenLocationIsDecided() {
        val id = create().id()
        val (registeredAt, createdAt) = locationAndUpdateTimes(id)
        assertThat(registeredAt).isEqualTo(createdAt)

        patch(id, "1", """"name":"새 이름"""")
        patch(id, "2", """"position":{"latitude":36.343492,"longitude":127.392925}""")
        patch(id, "2", """"name":"또 새 이름","position":{"latitude":36.343492,"longitude":127.392925}""")
        val (kept, renamedAt) = locationAndUpdateTimes(id)
        assertThat(kept).isEqualTo(registeredAt)
        assertThat(renamedAt).isAfter(registeredAt)

        // 행정구역을 확인하지 못해도 위치를 정한 시각은 남아, 배치가 이 장소를 먼저 조회한다.
        regions.answer = { null }
        patch(id, "3", """"position":{"latitude":37.5,"longitude":127.0}""")
        val (movedAt, updatedAt) = locationAndUpdateTimes(id)
        assertThat(movedAt).isAfter(registeredAt).isEqualTo(updatedAt)
    }

    @Test
    @DisplayName("조회하는 동안 좌표가 또 바뀌면 나중에 정한 시각이 남고, 늦게 끝난 조회가 되돌리지 않는다")
    fun keepsLatestLocationTime() {
        val id = create().id()
        var latest: Instant? = null

        regions.answer = {
            regions.answer = { JUNGGU }
            patch(id, "2", """"position":{"latitude":37.5,"longitude":127.0}""")
            latest = locationAndUpdateTimes(id).first
            SEOGU
        }
        patch(id, "1", """"position":{"latitude":36.35,"longitude":127.39}""")

        val (changedAt, updatedAt) = locationAndUpdateTimes(id)
        assertThat(changedAt).isNotNull().isEqualTo(latest).isEqualTo(updatedAt)
    }

    @Test
    @DisplayName("조회하는 동안 장소를 잠그지 않는다. 그사이 좌표가 바뀌면 늦게 온 결과를 저장하지 않고, 좌표가 그대로면 저장한다")
    fun ignoresStaleResult() {
        val id = create().id()

        // 첫 조회가 끝나기 전에 다른 수정이 좌표를 또 바꾸고 행정구역까지 저장한다.
        regions.answer = {
            regions.answer = { JUNGGU }
            patch(id, "2", """"position":{"latitude":37.5,"longitude":127.0}""")
            SEOGU
        }
        val late = patch(id, "1", """"position":{"latitude":36.35,"longitude":127.39}""")
        assertThat(late["version"].asString()).isEqualTo("2")
        assertThat(late.regionName()).isNull()
        assertThat(regionColumns(id)).isEqualTo("서울특별시,중구,11020,명동")

        regions.answer = {
            patch(id, "4", """"name":"새 이름"""")
            SEOGU
        }
        assertThat(patch(id, "3", """"position":{"latitude":36.36,"longitude":127.39}""").regionName()).isEqualTo("탄방동")
        val current = get(id)
        assertThat(current["version"].asString()).isEqualTo("5")
        assertThat(current["place"]["name"].asString()).isEqualTo("새 이름")
        assertThat(regionColumns(id)).isEqualTo("대전광역시,서구,25030,탄방동")
    }

    class ScriptedRegions : FindRegionPort {
        val asked = CopyOnWriteArrayList<GeoPosition>()

        @Volatile
        var answer: () -> ConfirmedRegion? = { null }

        override suspend fun regionAt(position: GeoPosition): ConfirmedRegion? {
            asked += position
            // 답을 만드는 동안 다른 요청을 보내고 기다릴 수 있어, 서버의 이벤트 루프를 막지 않는 스레드에서 돌린다.
            return withContext(Dispatchers.IO) { answer() }
        }
    }

    @TestConfiguration
    class Config {
        @Bean
        @Primary
        fun scriptedRegions() = ScriptedRegions()
    }

    companion object {
        private val SEOGU = ConfirmedRegion(PlaceRegion("대전광역시", "서구", "탄방동"), "25030")
        private val JUNGGU = ConfirmedRegion(PlaceRegion("서울특별시", "중구", "명동"), "11020")

        @JvmStatic
        @DynamicPropertySource
        fun database(registry: DynamicPropertyRegistry) = PostgresTestDatabase.registerR2dbc(registry)
    }
}
