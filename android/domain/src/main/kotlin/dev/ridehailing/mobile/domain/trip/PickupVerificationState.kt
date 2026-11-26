package dev.ridehailing.mobile.domain.trip

/**
 * Domain contract for Pickup PIN Verification state (docs/01 §4.7, §6.10, docs/05D §14.2 D-W10-02).
 *
 * Invariants:
 * - UI is NOT authoritative until W12 challenge integration.
 * - StartTrip must never be enabled without confirmed verification evidence (RHI-022).
 * - Never log or persist plaintext PIN secrets (ARCH-RH-016).
 * - [Failed], [Expired] and [Revoked] are canonical outcomes (RHI-030), but the
 *   production transport/refetch port does not exist yet. Only explicitly typed
 *   test fixtures may produce them; HTTP status codes are never mapped to them.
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

    /** Wrong: the server rejected the PIN (RHI-030). */
    data class Failed(
        val reason: String
    ) : PickupVerificationState

    /** Expired: the current challenge lifetime elapsed (RHI-029/RHI-030). */
    data object Expired : PickupVerificationState

    /** Revoked or superseded: the challenge no longer belongs to the current assignment. */
    data object Revoked : PickupVerificationState

    /** Refreshing: the canonical challenge/verification state is being re-read. */
    data object Refreshing : PickupVerificationState
}
