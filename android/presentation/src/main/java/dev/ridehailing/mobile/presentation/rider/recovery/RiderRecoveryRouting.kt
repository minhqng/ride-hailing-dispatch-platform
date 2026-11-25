package dev.ridehailing.mobile.presentation.rider.recovery

/**
 * Pure canonical Trip-state to Rider recovery destination table
 * (A-W13-M01, docs/05A §17.3).
 *
 * The table is deliberately independent of Compose and Navigation so it can
 * be tested without a device. It never reads the local recovery marker: a
 * marker only becomes a destination after the canonical Trip refetch supplies
 * one of these server-owned states (RHI-019).
 *
 * Navigation gap (documented, not hidden): the current RiderGraph exposes a
 * single `RiderTrip(tripId)` destination that renders every canonical phase.
 * There are no distinct Matching/Rescue/Pickup/Receipt routes yet, so wiring
 * this table to distinct destinations would require new route ownership.
 * `StartupRecoveryCoordinator` therefore uses only the low-risk part of the
 * table: a terminal canonical snapshot clears the recovery marker and lands on
 * Home (RiderDefault) instead of restoring a stale Ride. Distinct destinations
 * can be wired once the graph owns real Receipt/Rescue/Pickup screens.
 */
enum class RiderRecoveryDestination {
    Matching,
    Assigned,
    Live,
    Pickup,
    Rescue,
    Receipt,
    Home
}

object RiderRecoveryRouting {

    /**
     * Maps a canonical server state to its recovery destination.
     * Unknown/null states return null (fail closed, never a fabricated route).
     */
    fun destinationFor(canonicalState: String?): RiderRecoveryDestination? =
        when (canonicalState) {
            "MATCHING" -> RiderRecoveryDestination.Matching
            "DRIVER_RESERVED", "DRIVER_ACCEPTED" -> RiderRecoveryDestination.Assigned
            "IN_PROGRESS" -> RiderRecoveryDestination.Live
            "READY_TO_START" -> RiderRecoveryDestination.Pickup
            "RECOVERING" -> RiderRecoveryDestination.Rescue
            "COMPLETED" -> RiderRecoveryDestination.Receipt
            "CANCELLED", "MATCH_FAILED" -> RiderRecoveryDestination.Home
            else -> null
        }

    /** Terminal states whose safe recovery marker must be cleared. */
    fun isTerminal(canonicalState: String?): Boolean =
        canonicalState == "COMPLETED" ||
            canonicalState == "CANCELLED" ||
            canonicalState == "MATCH_FAILED"

    /** Alias used by recovery callers: only a canonical terminal snapshot clears. */
    fun clearsRecoveryMarker(canonicalState: String?): Boolean = isTerminal(canonicalState)
}
