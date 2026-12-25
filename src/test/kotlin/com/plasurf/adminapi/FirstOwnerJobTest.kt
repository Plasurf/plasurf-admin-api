package com.plasurf.adminapi

import com.plasurf.adminapi.shared.mail.smtp.FakeSmtpServer
import com.plasurf.adminapi.support.InvitationFixtures
import com.plasurf.adminapi.support.PostgresTestDatabase
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

// plasurf-docs infrastructure/initial-setup.md "배포와 역할 준비": 비웹 모드로 시작해 한 번 처리하고 종료한다.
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
    @DisplayName("승인된 이메일이 없거나 형식이 틀리면 1, 모르는 옵션이면 2로 끝난다")
    fun rejectsInvalidInput() {
        listOf("", "not-an-email").forEach {
            assertThat(FirstOwnerJob.run(settings("plasurf.first-owner.email" to it))).`as`(it).isEqualTo(1)
        }
        assertThat(FirstOwnerJob.run(listOf("--reisue"))).isEqualTo(2)
        assertThat(FirstOwnerJob.run(listOf("reissue"))).isEqualTo(2)
    }

    @Test
    @DisplayName("메일 링크에 쓸 관리자 웹 주소의 형식이 틀리면 발급하지 않고 실패한다")
    fun rejectsInvalidOrigin() {
        assertThatThrownBy {
            FirstOwnerJob.run(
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
