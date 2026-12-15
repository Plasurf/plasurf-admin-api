package com.plasurf.adminapi.auth.adapter.outbound.persistence

import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

// timestamptz 열은 OffsetDateTime으로 읽고 쓴다. 도메인은 Instant만 다룬다.
internal fun Instant.toUtcOffset(): OffsetDateTime = atOffset(ZoneOffset.UTC)
