package com.plasurf.adminapi.shared.log.logback

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.spi.LoggingEvent
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.springframework.boot.env.YamlPropertySourceLoader
import org.springframework.core.io.FileSystemResource
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.Instant

// plasurf-docs infrastructure/operations.md "로그". 필드 이름과 심각도 값은 Cloud Logging LogEntry를 따르고 plasurf-api와 같다.
class CloudLoggingFormatterTest {
    private val formatter = CloudLoggingFormatter()
    private val json = JsonMapper.builder().build()
    private val context = LoggerContext()

    @Test
    @DisplayName("정한 필드만 싣고, 요청의 값은 requestId와 추적 ID 필드에 넣는다")
    fun writesOnlyDefinedFields() {
        val line = parse(formatter.format(event("저장 {}건", mdc = mapOf("requestId" to "r-1", "traceId" to TRACE_ID), args = arrayOf(3))))

        assertThat(line.propertyNames())
            .containsExactly("time", "severity", "message", "logger", "thread", "requestId", "logging.googleapis.com/trace")
        assertThat(line["time"].asString()).isEqualTo("2026-01-02T03:04:05.123456Z")
        assertThat(line["severity"].asString()).isEqualTo("INFO")
        assertThat(line["message"].asString()).isEqualTo("저장 3건")
        assertThat(line["logger"].asString()).isEqualTo("com.plasurf.test")
        assertThat(line["thread"].asString()).isEqualTo("worker-1")
        assertThat(line["requestId"].asString()).isEqualTo("r-1")
        assertThat(line["logging.googleapis.com/trace"].asString()).isEqualTo(TRACE_ID)
    }

    @ParameterizedTest
    @CsvSource("ERROR,ERROR", "WARN,WARNING", "INFO,INFO", "DEBUG,DEBUG", "TRACE,DEBUG")
    @DisplayName("심각도는 Cloud Logging이 읽는 이름이다")
    fun mapsSeverity(
        level: String,
        severity: String,
    ) {
        assertThat(parse(formatter.format(event("x", level = Level.toLevel(level))))["severity"].asString()).isEqualTo(severity)
    }

    @Test
    @DisplayName("요청 밖이고 예외가 없으면 그 필드가 없고, MDC의 다른 값은 싣지 않는다")
    fun omitsAbsentAndUnknownFields() {
        val output = formatter.format(event("시작", mdc = mapOf("email" to "a@b.test")))

        assertThat(parse(output).propertyNames()).containsExactly("time", "severity", "message", "logger", "thread")
        assertThat(output).doesNotContain("a@b.test")
    }

    @Test
    @DisplayName("문장에 줄바꿈이나 JSON이 있어도 한 줄이고, 예외 스택은 원인까지 같은 줄의 stack_trace에 싣는다")
    fun keepsOneLinePerEvent() {
        val message = "첫 줄\n{\"severity\":\"ERROR\"}\r\n끝 \\ \" \t"
        val error = IllegalStateException("겉", IllegalArgumentException("속"))

        val output = formatter.format(event(message, error = error))

        assertThat(output).endsWith("\n")
        assertThat(output.dropLast(1)).doesNotContain("\n", "\r")
        val line = parse(output)
        assertThat(line["severity"].asString()).isEqualTo("INFO")
        assertThat(line["message"].asString()).isEqualTo(message)
        assertThat(line["stack_trace"].asString())
            .startsWith("java.lang.IllegalStateException: 겉")
            .contains("\tat ${javaClass.name}", "Caused by: java.lang.IllegalArgumentException: 속")
    }

    @Test
    @DisplayName("문장과 스택이 모두 한글로 길어도 각각 40,000자에서 잘라 한 건이 Cloud Logging의 상한 256KiB를 넘지 않는다")
    fun fitsEntryLimit() {
        val korean = "가".repeat(200_000)

        val output = formatter.format(event(korean, error = IllegalStateException(korean), mdc = mapOf("requestId" to "r-1")))

        assertThat(output.toByteArray().size).isLessThan(256 * 1024)
        assertThat(parse(output)["message"].asString()).hasSize(40_000)
        assertThat(parse(output)["stack_trace"].asString()).hasSize(40_000)
        assertThat(parse(output)["requestId"].asString()).isEqualTo("r-1")
    }

    @Test
    @DisplayName("상한이 이모지 가운데면 그 글자를 빼고 자른다")
    fun doesNotSplitSurrogatePair() {
        val output = formatter.format(event("a".repeat(39_999) + "😀"))

        assertThat(parse(output)["message"].asString()).isEqualTo("a".repeat(39_999))
    }

    // 테스트 설정(config/application.yaml)은 텍스트 로그로 바꾸므로 운영 설정 파일을 직접 읽는다.
    @Test
    @DisplayName("설정을 따로 주지 않은 환경의 로그 형식은 이 클래스다")
    fun isTheDefaultFormat() {
        val settings = YamlPropertySourceLoader().load("application", FileSystemResource("src/main/resources/application.yaml")).single()

        assertThat(settings.getProperty("logging.structured.format.console").toString()).isEqualTo(CloudLoggingFormatter::class.java.name)
    }

    private fun event(
        message: String,
        level: Level = Level.INFO,
        error: Throwable? = null,
        mdc: Map<String, String> = emptyMap(),
        args: Array<Any>? = null,
    ) = LoggingEvent(Logger::class.java.name, context.getLogger("com.plasurf.test"), level, message, error, args).apply {
        setInstant(Instant.parse("2026-01-02T03:04:05.123456Z"))
        threadName = "worker-1"
        setMDCPropertyMap(mdc)
    }

    private fun parse(output: String): JsonNode = json.readTree(output)

    private companion object {
        const val TRACE_ID = "0af7651916cd43dd8448eb211c80319c"
    }
}
