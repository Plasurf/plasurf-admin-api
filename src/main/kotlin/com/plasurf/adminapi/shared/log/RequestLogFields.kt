package com.plasurf.adminapi.shared.log

/**
 * 요청마다 로그에 붙이는 값의 MDC 키. 근거: plasurf-docs infrastructure/operations.md "로그"
 *
 * 넣는 쪽(`shared/web`)과 로그로 쓰는 쪽(`shared/log/logback`)이 같은 키를 쓴다. 텍스트 로그의 `logging.pattern.correlation`도
 * [REQUEST_ID]를 읽는다.
 */
object RequestLogFields {
    const val REQUEST_ID = "requestId"
    const val TRACE_ID = "traceId"
}
