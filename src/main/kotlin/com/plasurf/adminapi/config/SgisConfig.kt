package com.plasurf.adminapi.config

import com.plasurf.adminapi.place.adapter.outbound.geocoding.SgisRegionAdapter
import com.plasurf.adminapi.place.adapter.outbound.geocoding.UnavailableRegionAdapter
import com.plasurf.adminapi.place.application.port.outbound.FindRegionPort
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock
import java.time.Duration

/**
 * 행정구역 조회 고르기. SGIS 인증 정보가 없으면 앱은 뜨고 행정구역을 비워 둔다. 하나만 있으면 설정 실수이므로 시작할 때 막는다.
 * 메시지에 값을 넣지 않는다.
 */
@Configuration(proxyBeanMethods = false)
class SgisConfig {
    @Bean
    fun findRegionPort(
        @Value("\${plasurf.sgis.consumer-key:}") consumerKey: String,
        @Value("\${plasurf.sgis.consumer-secret:}") consumerSecret: String,
        @Value("\${plasurf.sgis.timeout:3s}") timeout: Duration,
        clock: Clock,
    ): FindRegionPort {
        if (consumerKey.isEmpty() && consumerSecret.isEmpty()) {
            log.warn("SGIS 인증 정보가 없어 장소의 행정구역을 조회하지 않는다")
            return UnavailableRegionAdapter()
        }
        require(PRINTABLE.matches(consumerKey) && PRINTABLE.matches(consumerSecret)) {
            "ADMIN_SGIS_CONSUMER_KEY와 ADMIN_SGIS_CONSUMER_SECRET은 함께 넣고, 공백이나 줄바꿈이 없어야 한다"
        }
        require(timeout.isPositive && timeout <= MAX_TIMEOUT) { "ADMIN_SGIS_TIMEOUT은 0보다 크고 3초를 넘지 않아야 한다" }
        return SgisRegionAdapter(consumerKey, consumerSecret, timeout, clock)
    }

    private companion object {
        // plasurf-docs design/external-integrations.md "관리자 등록·좌표 변경"의 상한
        val MAX_TIMEOUT: Duration = Duration.ofSeconds(3)
        val PRINTABLE = Regex("[\\x21-\\x7e]+")
        val log = LoggerFactory.getLogger(SgisConfig::class.java)
    }
}
