package dev.ridehailing.mobile.domain.trip

import java.time.OffsetDateTime
import java.time.format.DateTimeParseException

/**
 * Current-assignment PickupChallenge returned by
 * `GET /rides/{tripId}/pickup-challenge` (A-W12-M07, RHI-029).
 *
 * The clear [pin] exists only in memory while the Rider screen renders the
 * current assignment. It is never written to DataStore, logs, analytics or
 * crash breadcrumbs. A successful read is still treated as expired when the
 * server-provided [expiresAt] is not parseable; callers must fail closed.
 */
data class PickupChallenge(
    val challengeId: String,
    val pin: String,
    val expiresAt: String,
    val state: String
) {
    /** True only for server states that still permit display/verification. */
    val isUsableState: Boolean
        get() = state == "ACTIVE" || state == "VERIFIED"

    /** Exactly six ASCII digits; anything else must never be rendered as a PIN. */
    val hasCanonicalPinShape: Boolean
        get() = pin.length == PIN_DIGITS && pin.all { it in '0'..'9' }

    /**
     * Fail-closed expiry check. An unparseable timestamp counts as expired so
     * a malformed wire value can never keep a PIN on screen indefinitely.
     */
    fun isExpiredAt(nowEpochMillis: Long): Boolean {
        val expiry = try {
            OffsetDateTime.parse(expiresAt).toInstant().toEpochMilli()
        } catch (_: DateTimeParseException) {
            return true
        } catch (_: java.time.DateTimeException) {
            return true
        }
        return expiry <= nowEpochMillis
    }

    companion object {
        const val PIN_DIGITS = 6
    }
}
