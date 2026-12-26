package com.plasurf.adminapi

import com.plasurf.adminapi.shared.mail.smtp.FakeSmtpServer
import com.plasurf.adminapi.support.InvitationFixtures
import com.plasurf.adminapi.support.PostgresTestDatabase
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension

// plasurf-docs infrastructure/initial-setup.md "배포와 역할 준비": 비웹 모드로 시작해 한 번 처리하고 종료한다.
@ExtendWith(OutputCaptureExtension::class)
class FirstOwnerJobTest {
    private val email = "command-owner@example.com"

    private fun settings(vararg extra: Pair<String, String>) =
        (database.appProperties + mapOf("plasurf.first-owner.email" to email) + extra).map { (name, value) -> "--$name=$value" }

    @Test
    @DisplayName("웹 서버와 로그인 제한·재설정 키 없이 앱을 띄워 메일을 보내고 0으로 끝난다")
    fun runsOnceWithoutWebServer() {
        val exitCode =
            FakeSmtpServer(FakeSmtpServer.Behavior.ACCEPT_THEN_DISCONNECT).use { smtp ->
                FirstOwnerJob.run(
                    emptyList(),
                    settings(
                        "plasurf.mail.sender" to "smtp",
                        "spring.mail.host" to "localhost",
                        "spring.mail.port" to smtp.port.toString(),
                        "spring.mail.properties.mail.smtp.starttls.enable" to "false",
                        "spring.mail.properties.mail.smtp.starttls.required" to "false",
                        // 이미 쓰는 포트를 줘도 웹 서버를 띄우지 않으므로 부딪히지 않는다.
                        "server.port" to smtp.port.toString(),
                        // 짧은 키는 빈을 만들 때 거절된다. 발급에 쓰지 않는 빈은 만들지 않는다.
                        "plasurf.login-throttle.hmac-key" to "short",
                        "plasurf.password-reset.hmac-key" to "short",
                    ),
                )
            }

        assertThat(exitCode).isZero()
        val account = runBlocking { InvitationFixtures(database.owner).accountByEmail(email) }!!
        assertThat(account.status).isEqualTo("INVITED")
        assertThat(account.deliveryStatus).isEqualTo("ACCEPTED")
    }

    @Test
    @DisplayName("승인된 이메일이 없거나 형식이 틀리면 1로 끝난다")
    fun rejectsInvalidEmail() {
        listOf("", "not-an-email").forEach {
            assertThat(FirstOwnerJob.run(emptyList(), settings("plasurf.first-owner.email" to it))).`as`(it).isEqualTo(1)
        }
    }

    // 승인된 이메일과 비웹 모드는 배포 설정이 정한다. 실행할 때 인자로 바꿀 수 있으면 안 된다.
    @Test
    @DisplayName("모르는 명령·옵션과 Spring 설정 인자는 앱을 띄우지 않고 2로 끝나며, 받은 값을 출력하지 않는다")
    fun rejectsUnknownArguments(output: CapturedOutput) {
        listOf(
            listOf("typo@example.com"),
            listOf("-${FirstOwnerJob.NAME}"),
            listOf(FirstOwnerJob.NAME, "typo@example.com"),
            listOf(FirstOwnerJob.NAME, "--reisue"),
            listOf(FirstOwnerJob.NAME, "--plasurf.first-owner.email=typo@example.com"),
            listOf(FirstOwnerJob.NAME, "--reissue", "--spring.main.web-application-type=reactive"),
        ).forEach { assertThat(runCommand(it)).`as`(it.toString()).isEqualTo(2) }

        assertThat(output.all).contains("사용법").doesNotContain("typo@example.com")
    }

    @Test
    @DisplayName("명령이 없으면 웹 서버를 띄우게 한다")
    fun noCommandMeansWebServer() {
        assertThat(runCommand(emptyList())).isNull()
        assertThat(runCommand(listOf("--server.port=8081"))).isNull()
    }

    @Test
    @DisplayName("메일 링크에 쓸 관리자 웹 주소의 형식이 틀리면 발급하지 않고 실패한다")
    fun rejectsInvalidOrigin() {
        assertThatThrownBy {
            FirstOwnerJob.run(
                emptyList(),
                settings(
                    "plasurf.security.allowed-origin" to "https://admin.example/",
                    "plasurf.first-owner.email" to "x@example.com",
                ),
            )
        }.hasStackTraceContaining("allowed-origin")

        assertThat(runBlocking { InvitationFixtures(database.owner).accountByEmail("x@example.com") }).isNull()
    }

    private companion object {
        val database = PostgresTestDatabase.isolated("first_owner_command")
    }
}
