package com.plasurf.adminapi.shared.time

import java.time.Clock
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

/**
 * DB에 저장할 현재 시각. PostgreSQL `timestamptz`의 정밀도인 마이크로초로 자른다.
 *
 * 자르지 않으면 DB가 반올림해 저장하므로 응답·감사 이벤트에 쓴 시각과 다시 읽은 시각이 달라진다.
 */
fun Clock.nowInMicros(): Instant = instant().truncatedTo(ChronoUnit.MICROS)

/** `timestamptz` 열에 쓸 값. 도메인은 [Instant]만 다루고 어댑터가 쓰기 직전에 바꾼다. */
fun Instant.toUtcOffset(): OffsetDateTime = atOffset(ZoneOffset.UTC)
