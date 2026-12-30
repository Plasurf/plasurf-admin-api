package com.plasurf.adminapi.auth.adapter.outbound.metrics

import com.plasurf.adminapi.auth.application.port.outbound.LoginMetricsPort
import com.plasurf.adminapi.auth.domain.LoginThrottleScope
import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.stereotype.Component

/** 로그인 지표를 Micrometer 카운터로 센다. 만들 때 0으로 등록해 첫 차단도 증가로 보이게 한다. */
@Component
class LoginMetricsAdapter(
    registry: MeterRegistry,
) : LoginMetricsPort {
    private val blocks =
        LoginThrottleScope.entries.associateWith {
            Counter
                .builder("plasurf.login.blocks")
                .tags("realm", "ADMIN", "scope", it.name)
                .register(registry)
        }

    override fun blocked(scope: LoginThrottleScope) = blocks.getValue(scope).increment()
}
