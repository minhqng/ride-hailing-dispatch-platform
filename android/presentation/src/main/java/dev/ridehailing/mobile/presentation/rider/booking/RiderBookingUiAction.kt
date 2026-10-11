package dev.ridehailing.mobile.presentation.rider.booking

/**
 * Screen UiActions for Rider booking (A-W04-M02, D-W02-04 conventions).
 * All UI events are discrete typed actions; duplicate/in-flight submits are gated by the
 * ViewModel, never by the composable.
 */
sealed interface RiderBookingUiAction {
    data class PickupLatitudeChanged(val value: String) : RiderBookingUiAction
    data class PickupLongitudeChanged(val value: String) : RiderBookingUiAction
    data class DropoffLatitudeChanged(val value: String) : RiderBookingUiAction
    data class DropoffLongitudeChanged(val value: String) : RiderBookingUiAction

    /** Starts a new logical submit (new idempotency key) from an input-bearing state. */
    data object SubmitRide : RiderBookingUiAction

    /** Resumes the retained pending submit with THE SAME key (NetworkUnavailable only). */
    data object RetryPending : RiderBookingUiAction

    /** Returns a terminal error state to Editing with inputs retained. */
    data object DismissError : RiderBookingUiAction
}
