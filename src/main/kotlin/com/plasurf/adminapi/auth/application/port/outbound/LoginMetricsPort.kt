package com.plasurf.adminapi.auth.application.port.outbound

import com.plasurf.adminapi.auth.domain.LoginThrottleScope

/** 로그인 지표. 근거: plasurf-docs infrastructure/operations.md "앱에서 보내는 지표" */
interface LoginMetricsPort {
    /** 실패가 쌓여 [scope]의 새 차단이 시작된 때. 이미 차단된 시도는 세지 않는다. */
    fun blocked(scope: LoginThrottleScope)
}
