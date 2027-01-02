package com.plasurf.adminapi

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication
import org.springframework.boot.security.autoconfigure.ReactiveUserDetailsServiceAutoConfiguration
import kotlin.system.exitProcess

// 기본 사용자를 만들지 않는다. 쓰지 않는 비밀번호를 생성해 시작 로그에 남긴다. 인증은 세션 쿠키로만 한다(config/SecurityConfig).
@SpringBootApplication(exclude = [ReactiveUserDetailsServiceAutoConfiguration::class])
class AdminApiApplication

fun main(args: Array<String>) {
    val exitCode = runCommand(args.toList())
    if (exitCode == null) runApplication<AdminApiApplication>(*args) else exitProcess(exitCode)
}

/**
 * 첫 인자가 `--`로 시작하지 않으면 명령으로 보고 실행한다. 모르는 명령에 웹 서버를 띄우면 Job이 끝나지 않으므로 바로 실패한다.
 *
 * @return 종료 코드. 명령이 없어 웹 서버를 띄워야 하면 `null`
 */
internal fun runCommand(args: List<String>): Int? {
    val command = args.firstOrNull()?.takeUnless { it.startsWith("--") } ?: return null
    return if (command == FirstOwnerJob.NAME) FirstOwnerJob.run(args.drop(1)) else FirstOwnerJob.usageError()
}
