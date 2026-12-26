package com.plasurf.adminapi

import com.plasurf.adminapi.account.adapter.inbound.cli.FirstOwnerCli
import com.plasurf.adminapi.config.AdminSecurityProperties
import kotlinx.coroutines.runBlocking
import org.springframework.beans.factory.getBean
import org.springframework.boot.WebApplicationType
import org.springframework.boot.builder.SpringApplicationBuilder

/**
 * `issue-first-owner [--reissue]`: 웹 서버 없이 최초 OWNER를 한 번 발급하고 끝난다.
 * 근거: plasurf-docs infrastructure/initial-setup.md "배포와 역할 준비"
 */
object FirstOwnerJob {
    const val NAME = "issue-first-owner"
    private const val REISSUE = "--reissue"
    private const val USAGE_ERROR = 2

    /** 잘못 넣은 이메일이 로그에 남지 않도록 받은 값은 출력하지 않는다. */
    fun usageError(): Int {
        System.err.println("명령이나 옵션이 틀렸다. 사용법: $NAME [$REISSUE]")
        return USAGE_ERROR
    }

    /**
     * @param args 운영자가 넘긴 옵션. Spring 설정(`--이름=값`)도 거절한다. 받으면 승인된 이메일과 비웹 모드를 덮어쓸 수 있다
     * @param settings 앱에 넘길 Spring 설정 인자. 테스트만 쓴다
     * @return 프로세스 종료 코드
     */
    fun run(
        args: List<String>,
        settings: List<String> = emptyList(),
    ): Int {
        if (args.any { it != REISSUE }) return usageError()
        return SpringApplicationBuilder(AdminApiApplication::class.java)
            .web(WebApplicationType.NONE)
            // 쓰는 빈만 만든다. 로그인 제한·비밀번호 재설정 키처럼 발급에 필요 없는 비밀값을 Job에 주지 않아도 된다.
            .lazyInitialization(true)
            .run(*settings.toTypedArray())
            .use { context ->
                // 메일 링크를 만드는 관리자 웹 주소의 형식을 확인한다. 지연 생성이라 직접 꺼내야 검사한다.
                context.getBean<AdminSecurityProperties>()
                runBlocking { context.getBean<FirstOwnerCli>().run(reissue = REISSUE in args) }
            }
    }
}
