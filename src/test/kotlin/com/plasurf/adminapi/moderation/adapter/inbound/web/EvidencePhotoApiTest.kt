package com.plasurf.adminapi.moderation.adapter.inbound.web

import com.plasurf.adminapi.moderation.adapter.outbound.storage.CloudStorageEvidencePhotoUrlAdapter
import com.plasurf.adminapi.moderation.application.port.outbound.SignEvidencePhotoUrlPort
import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.shared.storage.gcs.CloudStorageAccountUrlSigner
import com.plasurf.adminapi.support.AdminFixtures
import com.plasurf.adminapi.support.ModerationFixtures
import com.plasurf.adminapi.support.PostgresTestDatabase
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import org.springframework.http.HttpHeaders
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.reactive.server.WebTestClient
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

// plasurf-docs design/api/admin.md "신고 증빙 사진 열람", "신고와 조치의 보관 기한"
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class EvidencePhotoApiTest {
    @LocalServerPort
    private var port: Int = 0

    private val admins by lazy { AdminFixtures() }
    private val content by lazy { ModerationFixtures() }
    private val token by lazy { admins.sessionOf(runBlocking { admins.createAdmin(activeRoles = setOf(AdminRole.SUPERADMIN)) }.id) }
    private val owner by lazy { runBlocking { content.createMember() } }
    private val reporter by lazy { runBlocking { content.createMember() } }

    private fun get(
        snapshotId: UUID,
        photoId: Any,
        session: String? = token,
    ) = WebTestClient
        .bindToServer()
        .baseUrl("http://localhost:$port")
        .build()
        .get()
        .uri("/api/v1/report-snapshots/$snapshotId/photos/$photoId")
        .apply { session?.let { cookie("plasurf_admin_session", it) } }
        .exchange()

    private fun error(
        status: Int,
        code: String,
        response: WebTestClient.ResponseSpec,
    ) {
        response
            .expectStatus()
            .isEqualTo(status)
            .expectHeader()
            .doesNotExist(HttpHeaders.LOCATION)
            .expectBody()
            .jsonPath("$.code")
            .isEqualTo(code)
    }

    /** 사진 [photoIds]가 있는 게시글 증빙의 ID. */
    private fun snapshot(
        vararg photoIds: UUID,
        age: Duration = Duration.ofDays(1),
    ): UUID =
        runBlocking {
            val placeId = content.createPlace()
            val photos = photoIds.joinToString(",") { """{"id":"$it","objectKey":"reports/attempt/$it.webp","objectVersion":"17"}""" }
            content
                .report(
                    "POST",
                    content.createPost(owner, placeId),
                    owner,
                    reporter,
                    Instant.now().minus(age),
                    snapshotPayload = """{"schemaVersion":1,"content":{"placeId":"$placeId","text":null},"photos":[$photos]}""",
                ).snapshotId
        }

    @Test
    @DisplayName("요청한 증빙 사진의 저장된 버전을 2분간 여는 서명 URL로 302를 보내고, 응답을 캐시하지 않게 한다")
    fun redirectsToSignedUrl() {
        val (first, second) = listOf(UUID.randomUUID(), UUID.randomUUID())

        val headers =
            get(snapshot(first, second), second)
                .expectStatus()
                .isFound
                .expectHeader()
                .valueEquals(HttpHeaders.CACHE_CONTROL, "no-store, private")
                .expectHeader()
                .exists("X-Request-Id")
                .expectBody()
                .isEmpty
                .responseHeaders

        assertThat(headers.getFirst(HttpHeaders.LOCATION))
            .startsWith("https://storage.googleapis.com/test-evidence/reports/attempt/$second.webp?")
            .contains(
                "X-Goog-Credential=signer%40test.iam.gserviceaccount.com%2F",
                "X-Goog-Expires=120&",
                "&generation=17&",
                "&X-Goog-Signature=",
            )
    }

    @Test
    @DisplayName("보관이 끝난 증빙, 없는 증빙, 다른 증빙의 사진, 없는 사진은 모두 404다")
    fun hidesUnavailablePhotos() {
        val (photo, other, expired) = List(3) { UUID.randomUUID() }
        val snapshotId = snapshot(photo)
        snapshot(other)

        error(404, "NOT_FOUND", get(snapshot(expired, age = Duration.ofDays(100)), expired))
        error(404, "NOT_FOUND", get(UUID.randomUUID(), photo))
        error(404, "NOT_FOUND", get(snapshotId, other))
        error(404, "NOT_FOUND", get(snapshotId, UUID.randomUUID()))
    }

    @Test
    @DisplayName("SUPERADMIN이 아니면 증빙이나 사진이 있는지 알려 주지 않고 403이고, 세션이 없으면 401이다")
    fun requiresOperatePermission() {
        val photo = UUID.randomUUID()
        val snapshotId = snapshot(photo)
        val noRole = admins.sessionOf(runBlocking { admins.createAdmin(activeRoles = emptySet()) }.id)

        error(403, "FORBIDDEN", get(snapshotId, photo, noRole))
        error(403, "FORBIDDEN", get(snapshotId, UUID.randomUUID(), noRole))
        error(403, "FORBIDDEN", get(UUID.randomUUID(), photo, noRole))
        get(snapshotId, photo, session = null).expectStatus().isUnauthorized
    }

    /** IAM은 부르지 않고 서명만 정해 둔 값으로 바꾼다. */
    @TestConfiguration
    class Config {
        @Bean
        @Primary
        fun testEvidenceSigner(clock: Clock): SignEvidencePhotoUrlPort =
            CloudStorageEvidencePhotoUrlAdapter(
                CloudStorageAccountUrlSigner("signer@test.iam.gserviceaccount.com") { byteArrayOf(1) },
                "test-evidence",
                clock,
            )
    }

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun database(registry: DynamicPropertyRegistry) = PostgresTestDatabase.registerR2dbc(registry)
    }
}
