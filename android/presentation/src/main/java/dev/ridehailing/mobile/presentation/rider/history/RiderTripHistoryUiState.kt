package dev.ridehailing.mobile.presentation.rider.history

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.RideRating
import dev.ridehailing.mobile.domain.trip.RideReceipt
import dev.ridehailing.mobile.presentation.geocode.PlaceLabelUiState

/**
 * Screen UiState for the Rider trip-activity/history shell (D-W09-06).
 *
 * Canonical server sources: `GET /rides?limit&cursor` when the backend mode is
 * on, otherwise the v1 recovery-marker/per-Trip readback shell is preserved.
 */
sealed interface RiderTripHistoryUiState {
    data object Loading : RiderTripHistoryUiState

    /**
     * Canonical reads succeeded and confirmed no readable Trip for this
     * account. [message] carries the honest, non-fabricated explanation.
     */
    data class Empty(val message: String? = null) : RiderTripHistoryUiState

    data class Error(val message: String) : RiderTripHistoryUiState

    /**
     * Read-only presentation of the Trips the canonical contracts confirmed.
     * [nextCursor] is the opaque server cursor for the next page; [receipt] is
     * the detail overlay for one selected Trip (null while closed).
     */
    data class Content(
        val trips: List<TripHistoryItem>,
        val notice: String? = null,
        val nextCursor: String? = null,
        val isLoadingMore: Boolean = false,
        val paginationError: String? = null,
        val receipt: RiderReceiptUiState? = null,
        /**
         * Reverse-geocoded pickup/dropoff labels per Trip. The map is updated
         * asynchronously after the server list renders; an absent entry means
         * no resolution was requested (render the neutral stop label).
         */
        val placeLabels: Map<String, TripPlaceLabels> = emptyMap()
    ) : RiderTripHistoryUiState
}

/**
 * Label state for the two canonical endpoints of one history item. The list is
 * never blocked on these reads: each side independently moves from [Loading]
 * to a real label or to the neutral stop-name fallback.
 */
data class TripPlaceLabels(
    val pickup: PlaceLabelUiState = PlaceLabelUiState.Loading,
    val dropoff: PlaceLabelUiState = PlaceLabelUiState.Loading
)

/**
 * One canonically confirmed Trip in the activity shell.
 *
 * [fareAmountMinor]/[fareCurrency] are passed through verbatim from the
 * canonical snapshot (the wire contract makes fare mandatory; it is never
 * recalculated or defaulted locally).
 */
data class TripHistoryItem(
    val tripId: String,
    val state: String,
    val stateIsTerminal: Boolean,
    val fareAmountMinor: Long,
    val fareCurrency: String,
    val createdAt: String,
    val lastUpdatedAt: String,
    val isPaymentAuthorized: Boolean = false,
    val receiptState: ReceiptPresentation,
    val serviceTier: String? = null,
    val paymentMethod: String? = null,
    val arrivedAt: String? = null,
    val completedAt: String? = null,
    /** Canonical coordinates; null only on legacy payloads without a route. */
    val pickup: GeoPoint? = null,
    val dropoff: GeoPoint? = null
)

/**
 * Honest receipt/payment presentation states (D-W09-07). The C/A payment
 * contract is not available, so no state here represents payment success.
 */
enum class ReceiptPresentation {
    /** The ride is not terminal; payment finalization is still pending. */
    Pending,

    /**
     * Neutral: the ride is terminal, so a receipt IS available — it is fetched
     * on demand when the rider opens it. This state asserts nothing about
     * availability either way.
     */
    OnDemand,

    /**
     * A SETTLED failure: the on-demand receipt read for this Trip already
     * failed. It never means "not fetched yet".
     */
    ReceiptUnavailable
}

/**
 * Receipt/rating overlay for one selected Trip. A receipt is loaded on demand
 * from `GET /rides/{tripId}/receipt`; rating is written with
 * `POST /rides/{tripId}/rating` and never invents a paid/captured outcome.
 */
sealed interface RiderReceiptUiState {
    /** [tripId] tells a card which row is loading, not just that something is. */
    data class Loading(val tripId: String) : RiderReceiptUiState
    data class Loaded(val receipt: RideReceipt) : RiderReceiptUiState

    /** [tripId] keeps the failed read retryable without guessing the selection. */
    data class Error(val message: String, val tripId: String? = null) : RiderReceiptUiState
    data class RatingSubmitting(val receipt: RideReceipt) : RiderReceiptUiState
    data class RatingSubmitted(val receipt: RideReceipt, val rating: RideRating) : RiderReceiptUiState
    data class RatingFailed(val receipt: RideReceipt, val message: String) : RiderReceiptUiState
}
