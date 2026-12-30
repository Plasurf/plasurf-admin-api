package com.plasurf.adminapi.shared.mail.micrometer

import com.plasurf.adminapi.shared.mail.MailDeliveryStatus
import com.plasurf.adminapi.shared.mail.MailMetricsPort
import com.plasurf.adminapi.shared.mail.MailProviderLimit
import com.plasurf.adminapi.shared.mail.MailPurpose
import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry

/**
 * 메일 지표를 Micrometer 카운터로 센다. 이름과 라벨은 회원 API와 같고 `realm`만 `ADMIN`이다.
 * 모든 라벨 조합을 만들 때 0으로 등록한다. 누적값이라 그래야 첫 발생도 증가로 보인다.
 */
class MailMetricsAdapter(
    private val registry: MeterRegistry,
) : MailMetricsPort {
    private val sends =
        MailPurpose.entries.associateWith { purpose ->
            MailDeliveryStatus.entries.associateWith { counter("plasurf.mail.sends", purpose, "result", resultOf(it)) }
        }
    private val rateLimited = MailPurpose.entries.associateWith { counter("plasurf.mail.rate_limited", it) }
    private val providerLimits =
        MailPurpose.entries.associateWith { purpose ->
            MailProviderLimit.entries.associateWith {
                counter("plasurf.mail.provider_limit_exceeded", purpose, "limit_type", it.name)
            }
        }

    override fun sent(
        purpose: MailPurpose,
        status: MailDeliveryStatus,
    ) = sends.getValue(purpose).getValue(status).increment()

    override fun rateLimited(purpose: MailPurpose) = rateLimited.getValue(purpose).increment()

    override fun providerLimitExceeded(
        purpose: MailPurpose,
        limit: MailProviderLimit,
    ) = providerLimits.getValue(purpose).getValue(limit).increment()

    private fun counter(
        name: String,
        purpose: MailPurpose,
        vararg labels: String,
    ): Counter =
        Counter
            .builder(name)
            .tags("realm", "ADMIN", "purpose", purpose.name)
            .tags(*labels)
            .register(registry)

    private fun resultOf(status: MailDeliveryStatus) =
        when (status) {
            MailDeliveryStatus.ACCEPTED -> "ACCEPTED"
            MailDeliveryStatus.FAILED -> "FAILED"
            MailDeliveryStatus.UNKNOWN -> "UNCONFIRMED"
        }
}
