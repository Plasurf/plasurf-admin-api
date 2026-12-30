package com.plasurf.adminapi.shared.log.logback

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.spi.ThrowableProxyUtil
import com.plasurf.adminapi.shared.log.RequestLogFields
import org.springframework.boot.json.JsonWriter
import org.springframework.boot.logging.structured.JsonWriterStructuredLogFormatter

/**
 * Cloud Logging이 읽는 한 줄 JSON. `application.yaml`의 `logging.structured.format.console`에 이 클래스를 적어 쓴다.
 * 필드 이름, 심각도 값, 길이 상한은 plasurf-api의 같은 이름 클래스와 같다.
 *
 * 근거: plasurf-docs infrastructure/operations.md "로그"
 *
 * - Boot 내장 형식을 쓰지 않는다. 심각도를 `level: "WARN"`으로 적어 Cloud Logging의 `severity: "WARNING"`이 되지 않는다.
 * - MDC를 통째로 싣지 않고 아래에 적은 값만 싣는다. 나중에 누가 MDC에 넣은 값이 로그로 새지 않게 한다.
 */
class CloudLoggingFormatter :
    JsonWriterStructuredLogFormatter<ILoggingEvent>(JsonWriter.of<ILoggingEvent> { writeMembers(it) }.withNewLineAtEnd()) {
    private companion object {
        /**
         * `message`와 `stack_trace` 각각의 상한(글자 수). 로그 한 건이 256KiB를 넘으면 Cloud Logging에서 사라지거나 나뉜다.
         * 둘 다 한글(UTF-8 3바이트)로 가득 차도 240KB다.
         */
        const val MAX_TEXT_LENGTH = 40_000

        fun writeMembers(members: JsonWriter.Members<ILoggingEvent>) {
            members.add("time") { event -> event.instant.toString() }
            members.add("severity") { event -> severityOf(event.level) }
            members.add("message") { event -> truncate(event.formattedMessage.orEmpty()) }
            members.add("logger") { event -> event.loggerName }
            members.add("thread") { event -> event.threadName }
            members.add("requestId") { event -> event.mdcPropertyMap[RequestLogFields.REQUEST_ID] }.whenNotNull()
            // 추적 ID만 적는다. Cloud Logging은 `projects/…/traces/…` 형식보다 이 형식을 권한다.
            members.add("logging.googleapis.com/trace") { event -> event.mdcPropertyMap[RequestLogFields.TRACE_ID] }.whenNotNull()
            // Error Reporting은 stack_trace 필드의 스택을 모은다.
            members.add("stack_trace") { event -> event.throwableProxy?.let { truncate(ThrowableProxyUtil.asString(it)) } }.whenNotNull()
        }

        fun severityOf(level: Level): String =
            when {
                level.isGreaterOrEqual(Level.ERROR) -> "ERROR"
                level.isGreaterOrEqual(Level.WARN) -> "WARNING"
                level.isGreaterOrEqual(Level.INFO) -> "INFO"
                else -> "DEBUG"
            }

        fun truncate(text: String): String {
            if (text.length <= MAX_TEXT_LENGTH) return text
            // 이모지 같은 두 칸짜리 글자를 반으로 자르면 깨진 글자가 나간다.
            val splitsPair = text[MAX_TEXT_LENGTH - 1].isHighSurrogate()
            return text.take(if (splitsPair) MAX_TEXT_LENGTH - 1 else MAX_TEXT_LENGTH)
        }
    }
}
