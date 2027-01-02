package com.plasurf.adminapi.shared.metrics.google

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 받은 OTLP 지표 요청에서 이름, 라벨, 리소스 속성, 히스토그램의 구간만 읽는다. micrometer-registry-otlp의 protobuf 클래스는 쓰기 전용이라 직접 읽는다.
 * 필드 번호의 근거: https://github.com/open-telemetry/opentelemetry-proto 의 metrics/v1/metrics.proto
 *
 * @property resource 리소스 속성
 * @property points 값 하나마다 "지표 이름{라벨=값, ...}". 라벨은 이름순이다
 * @property histograms 히스토그램 값 하나마다 구간 경계와 구간별 횟수
 */
class OtlpMessage private constructor(
    val resource: Map<String, String>,
    val points: List<String>,
    val histograms: List<Histogram>,
) {
    data class Histogram(
        val bounds: List<Double>,
        val counts: List<Long>,
    )

    companion object {
        /** Metric에서 값을 담는 필드: gauge(5), sum(7), histogram(9), exponential_histogram(10), summary(11) */
        private val DATA_FIELDS = setOf(5, 7, 9, 10, 11)

        fun parse(request: ByteArray): OtlpMessage {
            val resourceMetrics = fields(request).flatMap { fields(it.bytes) }
            val resource = resourceMetrics.filter { it.number == 1 }.map { attributes(fields(it.bytes), 1) }
            val metrics =
                resourceMetrics
                    .filter { it.number == 2 }
                    .flatMap { fields(it.bytes) }
                    .filter { it.number == 2 }
                    .map { fields(it.bytes) }
            return OtlpMessage(
                resource.fold(emptyMap()) { all, one -> all + one },
                metrics.flatMap(::pointsOf),
                metrics.flatMap(::histogramsOf),
            )
        }

        private fun pointsOf(metric: List<Field>): List<String> {
            val name = metric.first { it.number == 1 }.text
            return metric.filter { it.number in DATA_FIELDS }.flatMap { data ->
                // 히스토그램 값의 라벨은 9번, 나머지 값의 라벨은 7번 필드다. 지수 히스토그램은 1번이다.
                val label = mapOf(9 to 9, 10 to 1).getOrDefault(data.number, 7)
                fields(data.bytes).filter { it.number == 1 }.map { name + attributes(fields(it.bytes), label).toSortedMap() }
            }
        }

        /** 구간별 횟수(6번)와 경계(7번)는 8바이트 값을 이어 붙인 필드다. */
        private fun histogramsOf(metric: List<Field>): List<Histogram> =
            metric.filter { it.number == 9 }.flatMap { fields(it.bytes) }.filter { it.number == 1 }.map { point ->
                val values = fields(point.bytes)

                fun packed(number: Int) =
                    values.filter { it.number == number }.flatMap { field ->
                        val buffer = ByteBuffer.wrap(field.bytes).order(ByteOrder.LITTLE_ENDIAN)
                        List(field.bytes.size / Long.SIZE_BYTES) { buffer.getLong() }
                    }
                Histogram(packed(7).map(Double::fromBits), packed(6))
            }

        private fun attributes(
            message: List<Field>,
            number: Int,
        ): Map<String, String> =
            message.filter { it.number == number }.associate { attribute ->
                val (key, value) = fields(attribute.bytes)
                key.text to fields(value.bytes).first().text
            }

        private class Field(
            val number: Int,
            val bytes: ByteArray,
        ) {
            val text get() = bytes.decodeToString()
        }

        private fun fields(message: ByteArray): List<Field> {
            var at = 0

            fun varint(): Long {
                var value = 0L
                var shift = 0
                while (true) {
                    val byte = message[at++].toLong()
                    value = value or ((byte and 0x7f) shl shift)
                    if (byte >= 0) return value
                    shift += 7
                }
            }
            return buildList {
                while (at < message.size) {
                    val tag = varint().toInt()
                    val size =
                        when (tag and 7) {
                            0 -> varint().let { 0 }
                            1 -> 8
                            5 -> 4
                            else -> varint().toInt()
                        }
                    add(Field(tag ushr 3, message.copyOfRange(at, at + size)))
                    at += size
                }
            }
        }
    }
}
