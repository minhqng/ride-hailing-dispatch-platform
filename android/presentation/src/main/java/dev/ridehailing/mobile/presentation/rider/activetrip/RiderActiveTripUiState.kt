package dev.ridehailing.mobile.presentation.rider.activetrip

import dev.ridehailing.mobile.domain.map.GeoPoint

/**
 * Screen-level state model for the Rider active-trip experience
 * (A-W05-M01, docs/05A §9.2 A-W05-M01/M02).
 *
 * Rules:
 * - Canonical states ([Matching], [Assigned], [Accepted], [ReadyToStart],
 *   [InProgress], [Recovering], [Completed], [Cancelled], [MatchFailed]) are
 *   rendered interpretations of a canonical server [dev.ridehailing.mobile.domain.trip.TripSnapshot].
 *   They carry server-owned fields verbatim (docs/01 §3.2, RHI-019).
 * - Client observation states ([Loading], [Refreshing], [NetworkUnavailable],
 *   [UnknownOutcome], [TripNotFound], [Unauthorized], [Inconsistent]) describe
 *   what the client could observe, never propose a business transition, and
 *   never erase or invent the last known committed assignment.
 * - A network failure never converts an active Trip into a terminal state.
 * - An unknown server state maps to [Inconsistent] (fail closed), never to
 *   a silent reinterpretation such as MATCHING.
 */
sealed interface RiderActiveTripUiState {

    /** Marker for the nine server-owned canonical states. */
    sealed interface Canonical : RiderActiveTripUiState {
        val trip: ActiveTripInfo
    }

    /**
     * Server-provided Trip fields rendered by every canonical state.
     * [assignedDriverId] and [reservationId] are both null when no assignment
     * is current; fare is always the canonical FareSnapshot, never recalculated.
     */
    data class ActiveTripInfo(
        val tripId: String,
        val statusVersion: Long,
        val matchingRound: Int,
        val assignedDriverId: String? = null,
        val reservationId: String? = null,
        val isPaymentAuthorized: Boolean = false,
        val fareAmountMinor: Long = 0L,
        val fareCurrency: String = "VND",
        val createdAt: String = "",
        val lastUpdatedAt: String = "",
        val matchingStage: String? = null,
        val matchingStatus: String? = null,
        val serviceTier: String? = null,
        val paymentMethod: String? = null,
        val arrivedAt: String? = null,
        /** Canonical payment state name (ONLINE_PAID, CASH_COLLECTED, …). */
        val paymentStatus: String? = null,
        /** Server truth: the assigned Driver confirmed cash collection. */
        val cashCollected: Boolean = false,
        /** Immutable cash confirmation timestamp; null until [cashCollected]. */
        val cashCollectedAt: String? = null,
        /** Server truth: this Trip was paid through the internal mock PSP. */
        val onlinePaid: Boolean = false,
        /** Immutable online payment timestamp; null until [onlinePaid]. */
        val onlinePaidAt: String? = null,
        /** Backend pickup point, never inferred locally. */
        val pickup: GeoPoint? = null,
        /** Backend dropoff point, never inferred locally. */
        val dropoff: GeoPoint? = null,
        /** Ordered intermediate stops from the backend, [] when absent. */
        val stops: List<GeoPoint> = emptyList(),
        /** Canonical backend state verbatim (for factual copy), never inferred. */
        val state: String = ""
    )

    data class CancelConfirm(val lastKnown: Canonical) : RiderActiveTripUiState
    data class CancelConflict(val lastKnown: Canonical) : RiderActiveTripUiState
    data class Cancelling(val lastKnown: Canonical) : RiderActiveTripUiState

    data object Loading : RiderActiveTripUiState

    data class Matching(
        override val trip: ActiveTripInfo,
        val isRefreshing: Boolean = false
    ) : Canonical

    data class Assigned(
        override val trip: ActiveTripInfo,
        val isRefreshing: Boolean = false
    ) : Canonical

    data class Accepted(
        override val trip: ActiveTripInfo,
        val isRefreshing: Boolean = false,
        /** Current-assignment PIN only; absent on every other state. */
        val pickupPin: PickupPinUiState? = null
    ) : Canonical

    data class ReadyToStart(
        override val trip: ActiveTripInfo,
        val isRefreshing: Boolean = false,
        /** Current-assignment PIN only; absent on every other state. */
        val pickupPin: PickupPinUiState? = null
    ) : Canonical

    data class InProgress(
        override val trip: ActiveTripInfo,
        val isRefreshing: Boolean = false
    ) : Canonical

    /** RECOVERING is nonterminal: same Trip/Fare, replacement pending (docs/01 §4.8). */
    data class Recovering(
        override val trip: ActiveTripInfo,
        val isRefreshing: Boolean = false
    ) : Canonical

    data class Completed(
        override val trip: ActiveTripInfo
    ) : Canonical

    data class Cancelled(
        override val trip: ActiveTripInfo
    ) : Canonical

    data class MatchFailed(
        override val trip: ActiveTripInfo
    ) : Canonical

    /**
     * A canonical refresh is in flight; [lastKnown] is the last confirmed
     * server snapshot and stays visible (never erased or invented).
     */
    data class Refreshing(
        val lastKnown: Canonical
    ) : RiderActiveTripUiState

    /** Transport unreachable; [lastKnown] stays visible when available. */
    data class NetworkUnavailable(
        val message: String,
        val lastKnown: Canonical? = null
    ) : RiderActiveTripUiState

    /**
     * Server outcome uncertain (timeout/5xx on a read): the Trip may have
     * advanced server-side. Honest pending state, never a fabricated outcome.
     */
    data class UnknownOutcome(
        val message: String,
        val lastKnown: Canonical? = null
    ) : RiderActiveTripUiState

    /** Server confirms the Trip no longer exists for this Rider. */
    data class TripNotFound(
        val message: String,
        val knownTripId: String? = null
    ) : RiderActiveTripUiState

    /**
     * Session expired or forbidden. Carries no Trip fields so stale private
     * data is never exposed after auth loss.
     */
    data class Unauthorized(
        val message: String
    ) : RiderActiveTripUiState

    /**
     * Fail-closed state for internally inconsistent snapshots (unknown server
     * state, or an assignment-bearing state without assignment data).
     * Never displays a fabricated Driver ID or booking status.
     */
    data class Inconsistent(
        val message: String,
        val lastKnown: Canonical? = null
    ) : RiderActiveTripUiState
}
