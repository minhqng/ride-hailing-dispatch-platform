package dev.ridehailing.mobile.presentation.driver.offer

import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptResult

/**
 * Pure action policy for the Driver Offer surface.
 *
 * The offer destination is a detail screen, so a back control is always
 * rendered (loading, ready, accepting and every action outcome). Once the
 * server has accepted the offer, Reject/Expire are no longer legal decisions:
 * the Driver owns the Trip, and the only remaining action is to open it.
 */
internal object DriverOfferExit {
    const val BACK_DESCRIPTION = "Quay lại Bảng điều khiển"

    /** Opens the Trip the server just assigned to this Driver. */
    const val OPEN_TRIP_LABEL = "Mở chuyến"

    /** Transitional copy while the Trip assignment is being opened. */
    const val OPENING_TRIP_LABEL = "Đang mở chuyến…"

    /**
     * True only when Reject/Expire are still meaningful decisions for this
     * offer. Accept owns the offer while submitting or checking, and a
     * confirmed/acknowledged accept is terminal for both decisions.
     */
    fun showsDecisionActions(state: DriverAcceptUiState): Boolean = when (state) {
        DriverAcceptUiState.Unavailable, is DriverAcceptUiState.Ready -> true
        DriverAcceptUiState.Submitting, DriverAcceptUiState.Checking -> false
        is DriverAcceptUiState.Outcome -> !isAccepted(state.result)
    }

    /**
     * Single action label shown in the accept outcome card once accepted.
     * Null keeps the ordinary status-check controls for unresolved outcomes.
     */
    fun openTripLabel(state: DriverAcceptUiState): String? {
        val result = (state as? DriverAcceptUiState.Outcome)?.result ?: return null
        return when (result) {
            is DriverAcceptResult.Acknowledged -> OPEN_TRIP_LABEL
            is DriverAcceptResult.Confirmed -> OPENING_TRIP_LABEL
            else -> null
        }
    }

    /** The server recorded this offer as this Driver's assignment. */
    fun isAccepted(state: DriverAcceptUiState): Boolean {
        val result = (state as? DriverAcceptUiState.Outcome)?.result ?: return false
        return isAccepted(result)
    }

    private fun isAccepted(result: DriverAcceptResult): Boolean =
        result is DriverAcceptResult.Acknowledged || result is DriverAcceptResult.Confirmed
}
