package dev.ridehailing.mobile.domain.trip

/**
 * Domain contract for Pickup PIN Verification state.
 *
 * Invariants:
 * - UI is NOT authoritative; only a server verify response may produce [Verified].
 * - StartTrip must never be enabled without confirmed verification.
 * - Never log or persist plaintext PIN secrets.
 * - [Failed], [Locked], [Expired] and [Revoked] are canonical server outcomes
 * produced by the authenticated verify transport, never guessed from
 *   an HTTP status without a parsed error envelope.
 */
sealed interface PickupVerificationState {
    val isVerified: Boolean get() = false

    /** Editing: the Driver may enter or replace the transient PIN. */
    data object Unverified : PickupVerificationState

    /** Submitting: one verification request is in flight. */
    data object Verifying : PickupVerificationState

    data class Verified(
        val challengeId: String,
        val verifiedAt: String
    ) : PickupVerificationState {
        override val isVerified: Boolean get() = true
    }

    /** Wrong: the server rejected the PIN. */
    data class Failed(
        val reason: String,
        /** Server-reported remaining attempts; null when the server omits it. */
        val remainingAttempts: Int? = null
    ) : PickupVerificationState

    /** Locked: too many wrong attempts; the server owns the retry window. */
    data class Locked(
        val retryAfterSeconds: Int? = null
    ) : PickupVerificationState

    /** Expired: the current challenge lifetime elapsed. */
    data object Expired : PickupVerificationState

    /** Revoked or superseded: the challenge no longer belongs to the current assignment. */
    data object Revoked : PickupVerificationState

    /** Refreshing: the canonical challenge/verification state is being re-read. */
    data object Refreshing : PickupVerificationState
}
