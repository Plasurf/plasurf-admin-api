package com.plasurf.adminapi

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication
import kotlin.system.exitProcess

@SpringBootApplication
class AdminApiApplication

fun main(args: Array<String>) {
    // 첫 인자가 옵션이 아니면 명령이다. 모르는 명령에 웹 서버를 띄우면 Job이 끝나지 않으므로 바로 실패한다.
    val command = args.firstOrNull()?.takeUnless { it.startsWith("-") }
    when (command) {
        null -> {
            runApplication<AdminApiApplication>(*args)
        }

        FirstOwnerJob.NAME -> {
            exitProcess(FirstOwnerJob.run(args.drop(1)))
        }

        else -> {
            System.err.println("모르는 명령: $command")
            exitProcess(2)
        }
    }
}
