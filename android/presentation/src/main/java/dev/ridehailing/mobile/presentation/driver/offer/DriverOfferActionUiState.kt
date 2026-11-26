package dev.ridehailing.mobile.presentation.driver.offer

import dev.ridehailing.mobile.domain.driver.offer.CurrentDriverOffer

/**
 * Screen state for the explicit server-owned Reject/Expire actions.
 *
 * Rules:
 * - [Available] exists only after [dev.ridehailing.mobile.domain.driver.offer.DriverOfferAuthority]
 *   confirms a current offer. Its deadline is display metadata; it never grants
 *   local expiry authority.
 * - Every outcome below is a distinct, explicit server reply. A transport or
 *   mapping failure is [ServerUnavailable], never a synthetic success.
 * - [Unavailable] means no authority or no server-confirmed current offer, so
 *   the UI must disable both actions.
 */
sealed interface DriverOfferActionUiState {
    data object Unavailable : DriverOfferActionUiState

    data class Available(val offer: CurrentDriverOffer) : DriverOfferActionUiState

    data object Rejecting : DriverOfferActionUiState
    data object Expiring : DriverOfferActionUiState

    data object Rejected : DriverOfferActionUiState
    data object Expired : DriverOfferActionUiState

    /** The exact offer was already resolved by an earlier attempt. */
    data object AlreadyResolved : DriverOfferActionUiState

    /** Stale/foreign reservation or the server no longer exposes it. */
    data object Stale : DriverOfferActionUiState

    /** The server still holds the offer because its deadline has not passed. */
    data object NotExpired : DriverOfferActionUiState

    data object SessionChanged : DriverOfferActionUiState

    /** The server could not confirm an explicit outcome. */
    data object ServerUnavailable : DriverOfferActionUiState
}
