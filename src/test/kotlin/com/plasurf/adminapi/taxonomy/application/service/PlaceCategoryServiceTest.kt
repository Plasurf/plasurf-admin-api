package com.plasurf.adminapi.taxonomy.application.service

import com.plasurf.adminapi.shared.auth.AdminPermissionDeniedException
import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.shared.auth.AuthenticatedAdmin
import com.plasurf.adminapi.shared.persistence.TransactionPort
import com.plasurf.adminapi.taxonomy.application.port.inbound.DescriptionChange
import com.plasurf.adminapi.taxonomy.application.port.inbound.PlaceCategoryPosition
import com.plasurf.adminapi.taxonomy.application.port.inbound.UpdatePlaceCategoryCommand
import com.plasurf.adminapi.taxonomy.application.port.outbound.PlaceCategoriesPort
import com.plasurf.adminapi.taxonomy.domain.CategoryIcon
import com.plasurf.adminapi.taxonomy.domain.CategoryStillPrimaryException
import com.plasurf.adminapi.taxonomy.domain.PlaceCategory
import com.plasurf.adminapi.taxonomy.domain.TaxonomyCode
import com.plasurf.adminapi.taxonomy.domain.TaxonomyNotFoundException
import com.plasurf.adminapi.taxonomy.domain.TaxonomyUsage
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

// 판정 순서(권한 → 대상 존재 → 대표 연결)와 쓰기 여부를 가짜 포트로 확인한다. plasurf-docs design/api/admin.md "카테고리 수정"
class PlaceCategoryServiceTest {
    private val stored = PlaceCategory(UUID.randomUUID(), "cafe", "카페", "음료를 파는 곳", "coffee", 1, true)

    private class FakePort(
        val category: PlaceCategory?,
        val primaryPlaces: Long,
    ) : PlaceCategoriesPort {
        val calls = mutableListOf<String>()

        override suspend fun findPage(
            after: PlaceCategoryPosition?,
            count: Int,
        ) = emptyList<PlaceCategory>().also { calls += "findPage" }

        override suspend fun usageOf(categoryIds: Collection<UUID>) = mapOf<UUID, TaxonomyUsage>().also { calls += "usageOf" }

        override suspend fun insert(
            category: PlaceCategory,
            at: Instant,
        ) = true.also { calls += "insert" }

        override suspend fun lockByCode(code: String) = category.also { calls += "lockByCode" }

        override suspend fun countPrimaryPlaces(categoryId: UUID) = primaryPlaces.also { calls += "countPrimaryPlaces" }

        override suspend fun update(
            category: PlaceCategory,
            at: Instant,
        ) {
            calls += "update:${category.name}:${category.active}"
        }
    }

    private fun service(port: FakePort) =
        PlaceCategoryService(
            categories = port,
            transactions =
                object : TransactionPort {
                    override suspend fun <T> inTransaction(block: suspend () -> T): T = block()
                },
            clock = Clock.fixed(Instant.parse("2026-12-15T00:00:00Z"), ZoneOffset.UTC),
        )

    private fun admin(vararg roles: AdminRole) =
        AuthenticatedAdmin(UUID.randomUUID(), UUID.randomUUID(), "a@example.com", roles.toSet(), Instant.MAX)

    private fun command(
        actor: AuthenticatedAdmin = admin(AdminRole.SUPERADMIN),
        name: String? = null,
        description: DescriptionChange? = null,
        icon: CategoryIcon? = null,
        active: Boolean? = null,
    ) = UpdatePlaceCategoryCommand(actor, TaxonomyCode.parse("cafe")!!, name, description, icon, null, active)

    @Test
    @DisplayName("SUPERADMIN이 아니면 저장소를 읽기 전에 403이다. OWNER만 가진 관리자도 같다")
    fun checksPermissionBeforeLoading() {
        listOf(admin(), admin(AdminRole.OWNER)).forEach { actor ->
            val port = FakePort(stored, 0)
            assertThatThrownBy { runBlocking { service(port).update(command(actor = actor, name = "x")) } }
                .isInstanceOf(AdminPermissionDeniedException::class.java)
            assertThat(port.calls).isEmpty()
        }
    }

    @Test
    @DisplayName("대상이 없으면 404이고, 대표 장소가 있으면 비활성화를 409로 거절하며 쓰지 않는다")
    fun rejectsMissingOrStillPrimary() {
        assertThatThrownBy { runBlocking { service(FakePort(null, 0)).update(command(name = "x")) } }
            .isInstanceOf(TaxonomyNotFoundException::class.java)

        val port = FakePort(stored, 3)
        assertThatThrownBy { runBlocking { service(port).update(command(name = "x", active = false)) } }
            .isInstanceOf(CategoryStillPrimaryException::class.java)
            .extracting { (it as CategoryStillPrimaryException).details }
            .isEqualTo(mapOf("affectedPlaceCount" to 3L))
        assertThat(port.calls).containsExactly("lockByCode", "countPrimaryPlaces")
    }

    @Test
    @DisplayName("비활성화가 아니면 대표 연결을 세지 않고, 바뀐 값이 없으면 쓰지 않는다")
    fun writesOnlyWhenChanged() {
        val unchanged = FakePort(stored, 3)
        val result =
            runBlocking { service(unchanged).update(command(name = "카페", description = DescriptionChange("음료를 파는 곳"), active = true)) }
        assertThat(result.name).isEqualTo("카페")
        assertThat(unchanged.calls).containsExactly("lockByCode", "usageOf")

        val changed = FakePort(stored, 0)
        runBlocking { service(changed).update(command(active = false)) }
        assertThat(changed.calls).containsExactly("lockByCode", "countPrimaryPlaces", "update:카페:false", "usageOf")
    }
}
