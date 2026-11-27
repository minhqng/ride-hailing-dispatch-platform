package dev.ridehailing.mobile.presentation.driver.offer

import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRef

/**
 * Screen UiState for Driver Offer presentation layer (D-W06-02).
 *
 * Rules:
 * - Represents presentation state only; server retains authority over Offer dispatch,
 *   reservation, expiry, and trip lifecycle.
 * - [OfferReady], [Accepting], and [Rejecting] carry the local domain reference [DriverOfferRef].
 * - [ExpiredConflict] represents terminal or conflicted state without local expiry transitions.
 * - [NoCurrentOffer] represents query succeeded confirming no active offer.
 * - [Refreshing] represents re-querying in flight while preserving previous offer context.
 * - [Error] represents query failure or service unavailability with user-facing message.
 */
sealed interface DriverOfferUiState {
    data object Loading : DriverOfferUiState

    data class OfferReady(
        val offer: DriverOfferRef,
        /**
         * Optional real Trip projection. Null when the offer surface has not
         * supplied it; the UI then shows explicit placeholders, never
         * fabricated fare/address/route values.
         */
        val details: DriverOfferTripDetails? = null
    ) : DriverOfferUiState

    data class Accepting(
        val offer: DriverOfferRef
    ) : DriverOfferUiState

    data class Rejecting(
        val offer: DriverOfferRef
    ) : DriverOfferUiState

    data class ExpiredConflict(
        val message: String = "This offer has expired or is no longer available."
    ) : DriverOfferUiState

    data object NoCurrentOffer : DriverOfferUiState

    data class Refreshing(
        val previousOffer: DriverOfferRef? = null
    ) : DriverOfferUiState

    data class Error(
        val message: String,
        val canRetry: Boolean = true
    ) : DriverOfferUiState
}
