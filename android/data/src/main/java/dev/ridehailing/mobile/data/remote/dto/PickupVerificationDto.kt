package dev.ridehailing.mobile.data.remote.dto

import kotlinx.serialization.Serializable

/**
 * Driver Pickup PIN verification request
 * (`POST /driver/rides/{tripId}/pickup/verify`, W12).
 *
 * The body intentionally contains no Driver or reservation identity: the
 * endpoint derives the Driver from the authenticated session and fences the
 * challenge against the server-side assignment.
 */
@Serializable
data class PickupVerifyRequestDto(
    val challengeId: String,
    val pin: String
)

/** Successful `verified=true` acknowledgement. */
@Serializable
data class PickupVerifyResponseDto(
    val verified: Boolean,
    val challengeId: String? = null,
    val state: String? = null
)

/**
 * Verify-endpoint error envelope. Extends the canonical ErrorEnvelope with the
 * PIN-specific attempt/lockout fields so typed errors can surface them.
 */
@Serializable
internal data class PickupVerifyErrorDto(
    val code: String,
    val message: String = "",
    val retryDirective: String? = null,
    val resourceId: String? = null,
    val remainingAttempts: Int? = null,
    val retryAfterSeconds: Int? = null
)
