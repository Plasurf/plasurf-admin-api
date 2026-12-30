package com.plasurf.adminapi.shared.web

import com.plasurf.adminapi.shared.log.RequestLogFields
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.slf4j.MDCContext
import org.springframework.web.server.CoWebFilter
import org.springframework.web.server.ServerWebExchange
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/*
 * 요청 ID와 추적 ID를 로그에 붙인다. 근거: plasurf-docs infrastructure/operations.md "로그"
 *
 * 로그 값(MDC)은 스레드에 붙는데 코루틴은 스레드를 옮겨 다닌다. MDCContext가 코루틴이 이어질 때마다 값을 넣고 멈출 때 되돌려,
 * 요청의 로그에는 빠지지 않고 같은 스레드가 처리하는 다른 요청에는 섞이지 않는다.
 */

/** 컨트롤러와 그 안에서 부르는 코루틴이 [requestId]를 로그에 붙이게 한다. [RequestIdFilter]가 요청마다 한 번 부른다. */
internal fun ServerWebExchange.startRequestLog(requestId: String) {
    val fields =
        buildMap {
            put(RequestLogFields.REQUEST_ID, requestId)
            traceIdOf(request.headers.getFirst("traceparent"))?.let { put(RequestLogFields.TRACE_ID, it) }
        }
    // Spring이 suspend 컨트롤러를 부를 때 쓰는 코루틴 컨텍스트다. 값을 넣으면 Spring의 기본 디스패처(Unconfined)도 함께 적어야 한다.
    attributes[CoWebFilter.COROUTINE_CONTEXT_ATTRIBUTE] = Dispatchers.Unconfined + MDCContext(fields)
}

/** 컨트롤러 밖에서 여는 코루틴(보안 필터의 `mono(...)`)에 넘길 로그 값. 디스패처는 부르는 쪽이 정한다. */
fun ServerWebExchange.requestLogContext(): CoroutineContext = mdcContext() ?: EmptyCoroutineContext

/** 코루틴이 아닌 곳에서 [block]이 남기는 로그에 요청의 값을 붙인다. */
internal fun ServerWebExchange.withRequestLog(block: () -> Unit) {
    val context = mdcContext() ?: return block()
    val previous = context.updateThreadContext(context)
    try {
        block()
    } finally {
        context.restoreThreadContext(context, previous)
    }
}

private fun ServerWebExchange.mdcContext(): MDCContext? =
    getAttribute<CoroutineContext>(CoWebFilter.COROUTINE_CONTEXT_ATTRIBUTE)?.get(MDCContext.Key)

/** 클라이언트도 보낼 수 있는 헤더라 W3C 형식(버전 00)과 전부 맞을 때만 쓴다. 모두 0인 ID는 W3C에서 무효다. */
private fun traceIdOf(traceparent: String?): String? = traceparent?.let { TRACEPARENT.matchEntire(it) }?.groupValues?.get(1)

private val TRACEPARENT = Regex("00-(?!0{32})([0-9a-f]{32})-(?!0{16})[0-9a-f]{16}-[0-9a-f]{2}")
