package dev.ridehailing.mobile.presentation.rider.tripcomplete

import dev.ridehailing.mobile.domain.trip.RideReceipt
import dev.ridehailing.mobile.presentation.rider.activetrip.DriverProfileUiState
import dev.ridehailing.mobile.presentation.rider.history.TripPlaceLabels

/**
 * Rider post-trip projection. It carries only canonical facts: the terminal
 * receipt, the already-loaded Driver profile and the server rating state.
 *
 * [receiptLoading] is a true loading state, never "no receipt"; [receiptError]
 * is a settled read failure. The rating empty state is derived from a loaded
 * receipt with no [RideReceipt.rating], not from a missing receipt.
 */
data class RiderTripCompleteUiState(
    val tripId: String,
    val receipt: RideReceipt? = null,
    val receiptLoading: Boolean = false,
    val receiptError: String? = null,
    val driverProfile: DriverProfileUiState = DriverProfileUiState.Unknown,
    val placeLabels: TripPlaceLabels? = null,
    val ratingSubmitting: Boolean = false,
    val ratingError: String? = null
)
