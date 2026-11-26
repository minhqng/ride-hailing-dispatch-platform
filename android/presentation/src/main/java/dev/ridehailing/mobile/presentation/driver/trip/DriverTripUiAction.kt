package dev.ridehailing.mobile.presentation.driver.trip

/**
 * Driver Trip UI actions (docs/05D §14.2, §15.3).
 */
sealed interface DriverTripUiAction {
    data object StartRide : DriverTripUiAction
    data object CompleteRide : DriverTripUiAction
    data object Refresh : DriverTripUiAction
    data object ReconcileUnknown : DriverTripUiAction
    data class DriverGoOffline(val onComplete: () -> Unit = {}) : DriverTripUiAction

    // Week 11 Ride Rescue actions (D-W11-01, D-W11-02, D-W11-04):
    data object RequestUnableToPickup : DriverTripUiAction
    data object DismissUnableToPickupConfirmation : DriverTripUiAction
    data object ConfirmUnableToPickup : DriverTripUiAction
    data class AcknowledgeSuperseded(val onComplete: () -> Unit = {}) : DriverTripUiAction

    /** Canonical arrival: POST /driver/rides/{tripId}/arrived. */
    data object ConfirmArrival : DriverTripUiAction
}

