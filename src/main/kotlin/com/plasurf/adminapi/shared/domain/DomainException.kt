package com.plasurf.adminapi.shared.domain

import java.time.Duration

/**
 * A business rule failure that the API reports to the client.
 *
 * The domain only states what kind of failure happened and which contract error code applies.
 * The inbound web adapter turns [kind] into an HTTP status (docs/conventions.md "오류 응답").
 *
 * @property code error code from plasurf-docs, e.g. `MODERATION_CONFLICT`.
 * @property clientMessage fixed message shown to the client. Never include internal causes,
 *   credentials, tokens, email addresses or report evidence (REVIEW.md R-08).
 * @property fieldErrors per-field codes defined by the contract, e.g. `reason` · `TOO_LONG`.
 * @property details extra values the contract defines for this error, e.g. `affectedPlaceCount`.
 * @property retryAfter when the client may retry; sent as `Retry-After` for [ErrorKind.RATE_LIMITED].
 */
open class DomainException(
    val kind: ErrorKind,
    val code: String,
    val clientMessage: String,
    val fieldErrors: List<FieldError> = emptyList(),
    val details: Map<String, Any?> = emptyMap(),
    val retryAfter: Duration? = null,
    cause: Throwable? = null,
) : RuntimeException(code, cause)

/** What went wrong, independent of transport. */
enum class ErrorKind {
    /** The input breaks a format or business rule. */
    INVALID,

    /** No valid administrator session. */
    UNAUTHENTICATED,

    /** The current role or request origin may not perform this action. */
    FORBIDDEN,

    /** The target does not exist or must not be revealed. */
    NOT_FOUND,

    /** The request conflicts with the current state, e.g. a stale version. */
    CONFLICT,

    /** Too many attempts; see [DomainException.retryAfter]. */
    RATE_LIMITED,

    /** A required dependency is temporarily unavailable. */
    UNAVAILABLE,
}

/** A contract-defined error code for one input field. */
data class FieldError(
    val field: String,
    val code: String,
)
