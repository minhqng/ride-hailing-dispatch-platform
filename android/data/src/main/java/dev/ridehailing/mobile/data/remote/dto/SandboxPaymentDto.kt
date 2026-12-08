package dev.ridehailing.mobile.data.remote.dto

import kotlinx.serialization.Serializable

/**
 * Wire answer for `POST|GET /rides/{tripId}/sandbox-payment`.
 *
 * The GET no-session answer is `{ "status": "NONE" }`, so every field except
 * [status] is nullable. Absent values stay null: the client never substitutes
 * a session id, amount, expiry or checkout URL.
 */
@Serializable
data class SandboxPaymentDto(
    val sessionId: String? = null,
    val status: String,
    val amountMinor: Long? = null,
    val currency: String? = null,
    val expiresAt: String? = null,
    val checkoutUrl: String? = null,
    val paidAt: String? = null
)
