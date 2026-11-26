package dev.ridehailing.mobile.presentation.rider.booking

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.presentation.map.MapPointTarget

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

    /** Commercial parity selection; the server remains pricing authority. */
    data class ServiceTierChanged(val value: String) : RiderBookingUiAction
    data class PaymentMethodChanged(val value: String) : RiderBookingUiAction

    /**
     * W14 map slice: one point was selected (or re-selected) on the map.
     * Carries an already-validated [GeoPoint]; the ViewModel formats it into
     * the canonical coordinate strings, so the map remains an input device and
     * never becomes a second business authority.
     */
    data class MapPointSelected(
        val target: MapPointTarget,
        val point: GeoPoint,
    ) : RiderBookingUiAction

    /** Starts a new logical submit (new idempotency key) from an input-bearing state. */
    data object SubmitRide : RiderBookingUiAction

    /** Resumes the retained pending submit with THE SAME key (NetworkUnavailable only). */
    data object RetryPending : RiderBookingUiAction

    /** Returns a terminal error state to Editing with inputs retained. */
    data object DismissError : RiderBookingUiAction
}
