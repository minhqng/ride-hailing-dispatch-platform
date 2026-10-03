package dev.ridehailing.mobile.presentation.rider.booking

/**
 * User actions for Rider Booking form (docs/04 §W4).
 */
sealed interface RiderBookingUiAction {
    data class UpdatePickupLat(val value: String) : RiderBookingUiAction
    data class UpdatePickupLon(val value: String) : RiderBookingUiAction
    data class UpdateDropoffLat(val value: String) : RiderBookingUiAction
    data class UpdateDropoffLon(val value: String) : RiderBookingUiAction
    data object RequestFarePreview : RiderBookingUiAction
    data object SubmitBooking : RiderBookingUiAction
    data object ClearError : RiderBookingUiAction
}
