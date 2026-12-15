package com.plasurf.adminapi.shared.mail.smtp

import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.utility.DockerImageName
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

/** 테스트용 Mailpit. 처음 쓸 때 한 번 띄우고, 끝나면 Testcontainers가 지운다(PostgresTestDatabase와 같다). */
object Mailpit {
    /** plasurf-infra/local/compose.yaml의 mailpit과 같은 이미지다. 바꿀 때 같이 바꾼다. */
    private val IMAGE =
        DockerImageName.parse("axllent/mailpit:v1.34.1@sha256:1c0beb8db617aa61841cfcbb166529a6c246f606059038e3b0bf08d609fbfb3d")

    private val container: GenericContainer<*> by lazy {
        GenericContainer(IMAGE)
            .withExposedPorts(SMTP_PORT, API_PORT)
            .waitingFor(Wait.forHttp("/readyz").forPort(API_PORT))
            .also { it.start() }
    }

    private val http = HttpClient.newHttpClient()
    private val json = JsonMapper.builder().build()

    val host: String get() = container.host
    val smtpPort: Int get() = container.getMappedPort(SMTP_PORT)

    fun clear() {
        call(HttpRequest.newBuilder(api("/api/v1/messages")).DELETE())
    }

    fun messages(): JsonNode = json.readTree(call(HttpRequest.newBuilder(api("/api/v1/messages")).GET()))["messages"]

    fun message(id: String): JsonNode = json.readTree(call(HttpRequest.newBuilder(api("/api/v1/message/$id")).GET()))

    private fun api(path: String) = URI.create("http://$host:${container.getMappedPort(API_PORT)}$path")

    private fun call(request: HttpRequest.Builder): String {
        val response = http.send(request.build(), HttpResponse.BodyHandlers.ofString())
        check(response.statusCode() == 200) { "Mailpit API ${response.statusCode()}" }
        return response.body()
    }

    private const val SMTP_PORT = 1025
    private const val API_PORT = 8025
}
