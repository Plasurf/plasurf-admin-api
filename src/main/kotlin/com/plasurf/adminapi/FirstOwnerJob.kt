package com.plasurf.adminapi

import com.plasurf.adminapi.account.adapter.inbound.cli.FirstOwnerCli
import com.plasurf.adminapi.config.AdminSecurityProperties
import kotlinx.coroutines.runBlocking
import org.springframework.beans.factory.getBean
import org.springframework.boot.WebApplicationType
import org.springframework.boot.builder.SpringApplicationBuilder

/**
 * `issue-first-owner [--reissue] [--이름=값 ...]`: 웹 서버 없이 최초 OWNER를 한 번 발급하고 끝난다.
 * 근거: plasurf-docs infrastructure/initial-setup.md "배포와 역할 준비"
 */
object FirstOwnerJob {
    const val NAME = "issue-first-owner"
    private const val REISSUE = "--reissue"
    private const val USAGE_ERROR = 2

    /** @return 프로세스 종료 코드 */
    fun run(args: List<String>): Int {
        // `--이름=값`은 Spring 설정이다. 나머지에서 오타(--reisue 등)를 조용히 넘기지 않는다.
        val (settings, options) = args.partition { it.startsWith("--") && '=' in it }
        if (options.any { it != REISSUE }) {
            System.err.println("사용법: $NAME [$REISSUE] [--이름=값 ...]")
            return USAGE_ERROR
        }
        return SpringApplicationBuilder(AdminApiApplication::class.java)
            .web(WebApplicationType.NONE)
            // 쓰는 빈만 만든다. 로그인 제한·비밀번호 재설정 키처럼 발급에 필요 없는 비밀값을 Job에 주지 않아도 된다.
            .lazyInitialization(true)
            .run(*settings.toTypedArray())
            .use { context ->
                // 메일 링크를 만드는 관리자 웹 주소의 형식을 확인한다. 지연 생성이라 직접 꺼내야 검사한다.
                context.getBean<AdminSecurityProperties>()
                runBlocking { context.getBean<FirstOwnerCli>().run(reissue = REISSUE in options) }
            }
    }
}
