package com.plasurf.adminapi.shared.web

import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import org.springframework.web.server.ServerWebExchange
import org.springframework.web.server.WebFilter
import org.springframework.web.server.WebFilterChain
import reactor.core.publisher.Mono
import java.util.UUID

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class RequestIdFilter : WebFilter {
    override fun filter(
        exchange: ServerWebExchange,
        chain: WebFilterChain,
    ): Mono<Void> {
        val requestId = UUID.randomUUID().toString()
        exchange.attributes[REQUEST_ID_ATTRIBUTE] = requestId
        exchange.response.headers.set("X-Request-Id", requestId)
        exchange.startRequestLog(requestId)
        // 감사 이벤트처럼 요청 ID가 필요한 출력 어댑터가 유스케이스 입력 없이 읽도록 리액터 컨텍스트에도 같은 키로 넣는다.
        // 코루틴에서는 ReactorContext로 읽힌다.
        return chain.filter(exchange).contextWrite { context -> context.put(REQUEST_ID_ATTRIBUTE, requestId) }
    }

    companion object {
        const val REQUEST_ID_ATTRIBUTE = "plasurf.requestId"
    }
}
