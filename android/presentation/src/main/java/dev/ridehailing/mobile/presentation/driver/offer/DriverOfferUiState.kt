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
 * - [OfferReady] carries the local domain reference [DriverOfferRef] plus the
 *   optional canonical Trip projection the server published.
 * - [NoCurrentOffer] represents a query that succeeded and confirmed no current
 *   offer; [ExpiredConflict] represents a server-declared expiry of the offer
 *   that was displayed. The two are never collapsed.
 * - [Refreshing] represents re-querying in flight while preserving previous offer context.
 * - [Error] represents query failure or service unavailability with user-facing message.
 *
 * There is no "Accepting"/"Rejecting" writer in the query/watch slice: those
 * members are retained for the explicit lifecycle path and the screen fails
 * closed if one is ever observed.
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

    /**
     * A terminal, server-declared end to the displayed offer: the authority
     * answered `EXPIRED`, so the window this Driver was offered has closed.
     *
     * It is a distinct outcome from [NoCurrentOffer] for the same reason
     * [dev.ridehailing.mobile.presentation.driver.home.DriverHomeOfferUiState]
     * keeps them apart: it must never claim that no offer was coming. It is
     * produced only by an authoritative query, never by a local timer, and it
     * retires the dead trip from the sheet so the next offer can replace it.
     */
    data class ExpiredConflict(
        val message: String = "This offer has expired or is no longer available."
    ) : DriverOfferUiState

    data object NoCurrentOffer : DriverOfferUiState

    data class Refreshing(
        val previousOffer: DriverOfferRef? = null
    ) : DriverOfferUiState

    data class Error(
        val message: String,
        val canRetry: Boolean = true,
        /**
         * Transport failure behind this state, kept for diagnosis only. It is
         * deliberately not part of [message]: nothing renders it, so a raw
         * exception can never reach the Driver.
         */
        val cause: Throwable? = null
    ) : DriverOfferUiState
}
