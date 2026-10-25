package dev.ridehailing.mobile.domain.trip

/**
 * Domain contract for Pickup PIN Verification state (docs/01 §4.7, §6.10, docs/05D §14.2 D-W10-02).
 *
 * Invariants:
 * - UI is NOT authoritative until W12 challenge integration.
 * - StartTrip must never be enabled without confirmed verification evidence (RHI-022).
 * - Never log or persist plaintext PIN secrets (ARCH-RH-016).
 */
sealed interface PickupVerificationState {
    val isVerified: Boolean get() = false

    data object Unverified : PickupVerificationState

    data object Verifying : PickupVerificationState

    data class Verified(
        val challengeId: String,
        val verifiedAt: String
    ) : PickupVerificationState {
        override val isVerified: Boolean get() = true
    }

    data class Failed(
        val reason: String
    ) : PickupVerificationState
}

