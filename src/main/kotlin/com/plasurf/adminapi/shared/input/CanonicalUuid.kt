package com.plasurf.adminapi.shared.input

import java.util.UUID

/**
 * 8-4-4-4-12 표준형 UUID만 읽는다. 대소문자는 가리지 않고, 표준형이 아니면 `null`이다. OpenAPI `format: uuid`.
 *
 * `UUID.fromString`은 `1-1-1-1-1` 같은 줄임 형식도 받으므로 표준형과 다시 비교한다.
 */
fun canonicalUuidOf(value: String): UUID? =
    try {
        UUID.fromString(value).takeIf { it.toString().equals(value, ignoreCase = true) }
    } catch (_: IllegalArgumentException) {
        null
    }
