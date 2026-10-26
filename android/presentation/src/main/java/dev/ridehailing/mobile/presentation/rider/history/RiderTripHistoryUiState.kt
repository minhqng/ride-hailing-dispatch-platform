package dev.ridehailing.mobile.presentation.rider.history

/**
 * Screen UiState for the Rider trip-activity/history shell (D-W09-06).
 *
 * Every state is server-derived or honestly unavailable: there is no local
 * history projection and no invented backend history endpoint.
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
     * Read-only presentation of the Trips the canonical contracts could
     * actually confirm. [notice] states the honest limitation of this shell.
     */
    data class Content(
        val trips: List<TripHistoryItem>,
        val notice: String? = null
    ) : RiderTripHistoryUiState
}

/**
 * One canonically confirmed Trip in the activity shell.
 *
 * [fareAmountMinor]/[fareCurrency] are passed through verbatim from the
 * canonical snapshot (the wire contract makes fare mandatory; it is never
 * recalculated or defaulted locally). [isPaymentAuthorized] is the canonical
 * Trip-side authorization flag, shown as a neutral server fact; it is not a
 * capture result and never stands in for a receipt. [receiptState] never
 * claims payment success, a receipt number, or a capture outcome.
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
    val receiptState: ReceiptPresentation
)

/**
 * Honest receipt/payment presentation states (D-W09-07). The C/A payment
 * contract is not available, so no state here represents payment success.
 */
enum class ReceiptPresentation {
    /** The ride is not terminal; payment finalization is still pending. */
    Pending,

    /** The ride is terminal but no receipt contract is available yet. */
    ReceiptUnavailable
}
