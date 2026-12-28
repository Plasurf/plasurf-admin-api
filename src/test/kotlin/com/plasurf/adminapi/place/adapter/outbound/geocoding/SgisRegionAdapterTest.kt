package com.plasurf.adminapi.place.adapter.outbound.geocoding

import com.plasurf.adminapi.place.domain.ConfirmedRegion
import com.plasurf.adminapi.place.domain.GeoPosition
import com.plasurf.adminapi.place.domain.PlaceRegion
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertTimeoutPreemptively
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

// SGIS 응답 해석과 토큰 재사용. 근거: plasurf-docs design/external-integrations.md "장소 행정구역 조회"
// 응답 모양은 SGIS OpenAPI 정의서의 예시를 따른다. 실제 SGIS는 부르지 않는다.
@ExtendWith(OutputCaptureExtension::class)
class SgisRegionAdapterTest {
    private val loopback = InetAddress.getLoopbackAddress()
    private val lookups = CopyOnWriteArrayList<Map<String, String>>()
    private val tokenRequests = CopyOnWriteArrayList<Map<String, String>>()
    private val issued = AtomicInteger()

    @Volatile
    private var now = Instant.parse("2026-12-28T00:00:00Z")

    private var answerToken: (HttpExchange) -> Unit = {
        it.reply(
            """{"result":{"accessToken":"$TOKEN-${issued.incrementAndGet()}","accessTimeout":"${now.plusSeconds(
                4 * 3600,
            ).toEpochMilli()}"},"errCd":0}""",
        )
    }
    private var answerLookup: (HttpExchange) -> Unit = { it.reply(FOUND) }

    // 응답을 보류한 처리기를 테스트가 끝날 때 풀어 준다.
    private val release = CountDownLatch(1)
    private val executor = Executors.newVirtualThreadPerTaskExecutor()
    private val server =
        HttpServer.create(InetSocketAddress(loopback, 0), 0).apply {
            createContext("/OpenAPI3/auth/authentication.json") {
                tokenRequests += it.query()
                answerToken(it)
            }
            createContext("/OpenAPI3/addr/rgeocodewgs84.json") {
                lookups += it.query()
                answerLookup(it)
            }
            executor = this@SgisRegionAdapterTest.executor
            start()
        }

    private val clock =
        object : Clock() {
            override fun getZone(): ZoneId = ZoneOffset.UTC

            override fun withZone(zone: ZoneId): Clock = this

            override fun instant(): Instant = now
        }

    private val position = GeoPosition(latitude = 36.343492, longitude = 127.392925)

    @AfterEach
    fun stop() {
        release.countDown()
        server.stop(0)
        executor.close()
    }

    private fun adapter(timeout: Duration = Duration.ofSeconds(10)) =
        SgisRegionAdapter(KEY, SECRET, timeout, clock, URI.create("http://${loopback.hostAddress}:${server.address.port}/OpenAPI3/"))

    private fun SgisRegionAdapter.find(at: GeoPosition = position) = runBlocking { regionAt(at) }

    @Test
    @DisplayName("경도를 x, 위도를 y로 행정동을 조회하고, 시·도와 시·군·구 코드를 앞자리 0을 지킨 채 잇는다")
    fun findsRegion() {
        assertThat(adapter().find()).isEqualTo(ConfirmedRegion(PlaceRegion("대전광역시", "서구", "탄방동"), "25030"))

        assertThat(tokenRequests).containsExactly(mapOf("consumer_key" to KEY, "consumer_secret" to SECRET))
        assertThat(lookups).containsExactly(
            mapOf("accessToken" to "$TOKEN-1", "x_coor" to "127.392925", "y_coor" to "36.343492", "addr_type" to "20"),
        )
    }

    @Test
    @DisplayName("0에 가까운 좌표도 지수 표기로 보내지 않는다")
    fun sendsPlainNumbers() {
        adapter().find(GeoPosition(latitude = 0.00001, longitude = -0.00002))

        assertThat(lookups.single()).containsEntry("x_coor", "-0.000020").containsEntry("y_coor", "0.000010")
    }

    @Test
    @DisplayName("빠진 값은 비우고, 시·도나 시·군·구 코드가 하나라도 없으면 코드를 만들지 않으며, 이름이 없어도 확인한 코드는 남긴다")
    fun keepsMissingValuesEmpty() {
        val adapter = adapter()
        answerLookup = { it.reply("""{"result":[{"sido_nm":"세종특별자치시","sido_cd":"29","sgg_nm":" "}],"errCd":0}""") }
        assertThat(adapter.find()).isEqualTo(ConfirmedRegion(PlaceRegion("세종특별자치시", null, null), null))

        answerLookup = { it.reply("""{"result":[{"sido_cd":"25","sgg_cd":"030"}],"errCd":0}""") }
        assertThat(adapter.find()).isEqualTo(ConfirmedRegion(names = null, sigunguCode = "25030"))

        listOf("""[{"sido_cd":"25"}]""", "[]", "null").forEach { result ->
            answerLookup = { it.reply("""{"result":$result,"errCd":0}""") }
            assertThat(adapter.find()).`as`(result).isNull()
        }
    }

    @Test
    @DisplayName("토큰은 만료 1분 전까지 다시 쓰고, 그 뒤에는 새로 발급한다. 동시에 조회해도 한 번만 발급한다")
    fun reusesToken() {
        val adapter = adapter()
        runBlocking { List(5) { async(Dispatchers.Default) { adapter.regionAt(position) } }.awaitAll() }
        assertThat(tokenRequests).hasSize(1)

        now = now.plusSeconds(4 * 3600 - 61)
        adapter.find()
        assertThat(tokenRequests).hasSize(1)

        now = now.plusSeconds(1)
        adapter.find()
        assertThat(tokenRequests).hasSize(2)
        assertThat(lookups.last()).containsEntry("accessToken", "$TOKEN-2")
    }

    @Test
    @DisplayName("토큰을 거절하면 새로 발급해 한 번만 다시 조회한다")
    fun renewsRejectedToken() {
        val adapter = adapter()
        answerLookup = { it.reply(if (lookups.last()["accessToken"] == "$TOKEN-1") ERROR_401 else FOUND) }
        assertThat(adapter.find()?.sigunguCode).isEqualTo("25030")
        assertThat(tokenRequests).hasSize(2)

        answerLookup = { it.reply(ERROR_401) }
        lookups.clear()
        assertThat(adapter.find()).isNull()
        assertThat(lookups).hasSize(2)
        assertThat(tokenRequests).hasSize(3)
    }

    @Test
    @DisplayName("결과가 없으면 경고 없이 비운다")
    fun noResult(output: CapturedOutput) {
        answerLookup = { it.reply("""{"errCd":-100,"errMsg":"검색결과가 존재하지 않습니다."}""") }

        assertThat(adapter().find()).isNull()
        assertThat(output.all).doesNotContain("SGIS")
    }

    @Test
    @DisplayName("오류 응답, 해석할 수 없는 본문, 리다이렉트, 끊긴 연결은 예외 없이 비우고, 인증 정보와 토큰, 본문을 로그에 남기지 않는다")
    fun failuresReturnNull(output: CapturedOutput) {
        val adapter = adapter()
        val answers =
            listOf<(HttpExchange) -> Unit>(
                { it.reply("$LEAK $TOKEN", status = 500) },
                { it.reply("<html>$LEAK $TOKEN</html>") },
                { it.reply("""{"errMsg":"$LEAK"}""") },
                { it.reply("""{"errCd":-200,"errMsg":"$LEAK"}""") },
                {
                    it.responseHeaders.add("Location", it.requestURI.toString())
                    it.reply("", status = 302)
                },
                { it.close() },
            )
        answers.forEachIndexed { index, answer ->
            answerLookup = answer
            assertThat(adapter.find()).`as`("조회 $index").isNull()
        }
        answers.forEachIndexed { index, answer ->
            answerToken = answer
            assertThat(adapter().find()).`as`("토큰 $index").isNull()
        }

        assertThat(output.all.split("SGIS 조회가 실패했다")).hasSize(answers.size * 2 + 1)
        assertThat(output.all).doesNotContain(KEY, SECRET, TOKEN, LEAK, "127.392925")
    }

    @Test
    @DisplayName("토큰 발급과 조회를 합쳐 제한 시간까지만 기다린다")
    fun limitsWaiting(output: CapturedOutput) {
        // 각각은 제한 시간 안에 끝나고 합치면 넘는다. 단계마다 따로 기다리면 성공한다. CI가 느려도 조회는 시작하도록 토큰은 일찍 준다.
        val (issue, reply) = answerToken to answerLookup
        answerToken = {
            Thread.sleep(500)
            issue(it)
        }
        answerLookup = {
            Thread.sleep(1_700)
            reply(it)
        }

        assertThat(adapter(Duration.ofSeconds(2)).find()).isNull()
        assertThat(lookups).hasSize(1)
        assertThat(output.all).contains("제한 시간 안에 끝나지 않았다")
    }

    @Test
    @DisplayName("SGIS가 응답하지 않으면 응답을 기다리지 않고 제한 시간에 끝낸다")
    fun returnsWhileResponseIsHeld(output: CapturedOutput) {
        answerLookup = {
            release.await()
            it.close()
        }

        val region = assertTimeoutPreemptively(Duration.ofSeconds(20)) { adapter(Duration.ofSeconds(2)).find() }

        assertThat(region).isNull()
        assertThat(lookups).hasSize(1)
        assertThat(output.all).contains("제한 시간 안에 끝나지 않았다")
    }

    private fun HttpExchange.query(): Map<String, String> =
        requestURI.rawQuery.split("&").associate {
            it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8)
        }

    private fun HttpExchange.reply(
        body: String,
        status: Int = 200,
    ) = use {
        val bytes = body.toByteArray()
        sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        if (bytes.isNotEmpty()) responseBody.write(bytes)
    }

    private companion object {
        // URL에서 뜻이 있는 문자가 섞여도 그대로 전달되는지 함께 본다.
        const val KEY = "test-only&key+1"
        const val SECRET = "test-only=secret%2"
        const val TOKEN = "test-only-token"
        const val LEAK = "provider-body"
        const val ERROR_401 = """{"errCd":-401,"errMsg":"인증 정보가 존재하지 않습니다"}"""
        const val FOUND =
            """{"result":[{"sido_cd":"25","sgg_nm":"서구","sido_nm":"대전광역시","emdong_cd":"570","sgg_cd":"030","emdong_nm":"탄방동"}],""" +
                """"errCd":0,"errMsg":"Success"}"""
    }
}
