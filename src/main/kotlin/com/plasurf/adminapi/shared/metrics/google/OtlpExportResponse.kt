package com.plasurf.adminapi.shared.metrics.google

import java.nio.BufferUnderflowException
import java.nio.ByteBuffer

/**
 * OTLP 지표 전송의 성공 응답(`ExportMetricsServiceResponse`)에서 거절한 값의 수를 읽는다.
 * 모두 받아들이고도 경고 문구(`error_message`)만 보낼 수 있어 본문이 있는지로 판정하지 않는다. 문구는 읽지 않는다.
 *
 * micrometer-registry-otlp의 protobuf 클래스는 쓰기 전용이라 직접 읽는다.
 * 근거: https://opentelemetry.io/docs/specs/otlp/ "Partial Success", opentelemetry-proto의 metrics_service.proto
 *
 * @return 거절한 값의 수. 응답을 해석하지 못하면 `null`
 */
internal fun rejectedDataPoints(response: ByteArray): Long? =
    try {
        val partialSuccess = fields(ByteBuffer.wrap(response))[PARTIAL_SUCCESS] as ByteBuffer?
        partialSuccess?.let { fields(it)[REJECTED_DATA_POINTS] as Long? } ?: 0
    } catch (e: BufferUnderflowException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    } catch (e: ClassCastException) {
        null
    }

private const val PARTIAL_SUCCESS = 1
private const val REJECTED_DATA_POINTS = 1
private const val MAX_VARINT_BITS = 64

/** 필드 번호별 값. varint는 [Long], 길이가 있는 필드는 [ByteBuffer]이고 고정 길이 필드는 건너뛴다. */
private fun fields(message: ByteBuffer): Map<Int, Any> =
    buildMap {
        while (message.hasRemaining()) {
            val tag = message.varint()
            val number = (tag ushr 3).toInt()
            when (val type = (tag and 7).toInt()) {
                0 -> put(number, message.varint())
                1 -> message.take(Long.SIZE_BYTES.toLong())
                2 -> put(number, message.take(message.varint()))
                5 -> message.take(Int.SIZE_BYTES.toLong())
                else -> throw IllegalArgumentException("모르는 필드 형식: $type")
            }
        }
    }

private fun ByteBuffer.varint(): Long {
    var value = 0L
    for (shift in 0 until MAX_VARINT_BITS step 7) {
        val byte = get().toLong()
        value = value or ((byte and 0x7f) shl shift)
        if (byte >= 0) return value
    }
    throw IllegalArgumentException("varint가 너무 길다")
}

private fun ByteBuffer.take(size: Long): ByteBuffer {
    require(size in 0..remaining()) { "필드 길이가 남은 본문보다 길다" }
    return slice(position(), size.toInt()).also { position(position() + size.toInt()) }
}
