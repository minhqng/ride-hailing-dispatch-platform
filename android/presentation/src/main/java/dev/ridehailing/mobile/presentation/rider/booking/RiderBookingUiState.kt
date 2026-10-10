package dev.ridehailing.mobile.presentation.rider.booking

import dev.ridehailing.mobile.domain.map.GeoPoint

/**
 * Screen state representation for Fare Preview contract (docs/04 §W4).
 * Truthfully exposes preview states without fabricating backend endpoints.
 */
sealed interface FarePreviewState {
    data object NotRequested : FarePreviewState
    data object Loading : FarePreviewState
    data class Available(
        val amountMinor: Long,
        val currency: String,
        val estimateNotice: String
    ) : FarePreviewState
    data class Unavailable(
        val message: String
    ) : FarePreviewState
}

/**
 * Screen UiState for Rider Booking form (docs/04 §W4).
 */
data class RiderBookingUiState(
    val pickupLatText: String = "10.762622",
    val pickupLonText: String = "106.660172",
    val dropoffLatText: String = "10.772622",
    val dropoffLonText: String = "106.670172",
    val validationError: String? = null,
    val validatedPickup: GeoPoint? = null,
    val validatedDropoff: GeoPoint? = null,
    val farePreviewState: FarePreviewState = FarePreviewState.NotRequested,
    val isBookingInProgress: Boolean = false,
    val bookingError: String? = null
)
