package dev.ridehailing.mobile.domain.driver

/**
 * Domain representation of local foreground location tracking lifecycle (D-W04-01).
 *
 * Invariants:
 * - [Running] indicates local FGS is actively capturing locations; does NOT imply backend Driver AVAILABLE.
 * - [Stopped] indicates local FGS has terminated; does NOT imply backend Driver OFFLINE.
 */
sealed interface TrackingState {
    data object Stopped : TrackingState
    data object Starting : TrackingState
    data class Running(
        val sessionId: String,
        val startedAt: Long
    ) : TrackingState
    data object Stopping : TrackingState
    data class RecoveryRequired(val reason: String) : TrackingState
    data class Error(val message: String) : TrackingState
}
