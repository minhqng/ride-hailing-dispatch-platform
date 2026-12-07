package dev.ridehailing.mobile.presentation.driver.home

import java.time.Instant

/**
 * What Driver Home is allowed to say about the server-owned current offer.
 *
 * This is the Home *indication* only. It carries no acceptance authority: the
 * Driver Offer destination still re-reads `GET /driver-offers/current` with its
 * own [dev.ridehailing.mobile.presentation.driver.offer.DriverOfferViewModel]
 * before any Accept/Reject/Expiry command exists, and only the server can
 * resolve a reservation.
 *
 * Rules:
 * - [Unavailable] means "nothing is known": the offer surface is not wired, the
 *   Driver is not in a state where an offer can exist, or no successful query
 *   has happened yet (including after a failed query or a foreground return).
 *   It is never rendered as an absence claim.
 * - [None] means a successful query confirmed there is no current offer.
 * - [Expired] means the server answered `EXPIRED`: an offer existed for this
 *   Driver and its server-owned window closed. It clears the banner but is a
 *   distinct outcome from [None] — it never claims "no offer was coming".
 * - [Incoming] exists only because a query answered `CURRENT`. Absent
 *   reservation/round/deadline values stay null and the UI shows them as
 *   unavailable instead of inventing them. A banner is therefore never
 *   presented from cached or inferred state: every [Incoming] value is the
 *   result of the most recent successful query.
 */
sealed interface DriverHomeOfferUiState {

    data object Unavailable : DriverHomeOfferUiState

    data object None : DriverHomeOfferUiState

    data object Expired : DriverHomeOfferUiState

    data class Incoming(
        val tripId: String,
        val reservationId: String?,
        val matchingRound: Int?,
        val expiresAt: Instant?
    ) : DriverHomeOfferUiState {
        init {
            require(tripId.isNotBlank()) { "tripId must not be blank" }
        }

        /**
         * Authoritative offer identity: Trip + reservation + matching round.
         * A new round or a different reservation is a different offer, so
         * polling never treats a replacement offer as the same one.
         */
        val identityKey: String
            get() = buildString {
                append(tripId)
                reservationId?.let { append('|').append(it) }
                matchingRound?.let { append('|').append(it) }
            }
    }
}

/**
 * One-shot navigation request into the existing Driver Offer destination.
 *
 * Emitted at most once per [DriverHomeOfferUiState.Incoming.identityKey] so a
 * repeated poll, a recomposition or a foreground return can never push the
 * same offer destination twice. The screen acknowledges it with
 * `onOfferNavigationHandled` after navigating.
 */
data class DriverHomeOfferNavigation(val identityKey: String)
