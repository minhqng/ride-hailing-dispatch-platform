package dev.ridehailing.mobile.presentation.driver.trip

/**
 * Driver Trip UI actions (docs/05D §14.2, §15.3).
 */
sealed interface DriverTripUiAction {
    data object StartRide : DriverTripUiAction
    data object CompleteRide : DriverTripUiAction
    data object Refresh : DriverTripUiAction

    /** Re-read only the map route after an unavailable/timeout result. */
    data object RetryRoute : DriverTripUiAction
    data object ReconcileUnknown : DriverTripUiAction
    data class DriverGoOffline(val onComplete: () -> Unit = {}) : DriverTripUiAction

    /** Pickup PIN digit edits from the Driver trip sheet. */
    data class PinChanged(val digits: String) : DriverTripUiAction

    /** Submit the current PIN to the server-authoritative verify endpoint. */
    data object PinSubmit : DriverTripUiAction

    // Week 11 Ride Rescue actions (D-W11-01, D-W11-02, D-W11-04):
    data object RequestUnableToPickup : DriverTripUiAction
    data object DismissUnableToPickupConfirmation : DriverTripUiAction
    data object ConfirmUnableToPickup : DriverTripUiAction
    data class AcknowledgeSuperseded(val onComplete: () -> Unit = {}) : DriverTripUiAction

    /** Canonical arrival: POST /driver/rides/{tripId}/arrived. */
    data object ConfirmArrival : DriverTripUiAction

    /** Server unread badge refresh while the Trip screen is STARTED. */
    data object PollChatUnread : DriverTripUiAction

    /** Chat was opened or the read cursor advanced; hide the badge now. */
    data object ClearChatUnread : DriverTripUiAction

    // Cash confirmation is available on completed cash trips pending collection.
    /** Opens the deliberate confirmation dialog ("Xác nhận đã thu tiền mặt"). */
    data object RequestCashCollectionConfirm : DriverTripUiAction

    /** Confirms collection of the authoritative frozen fare. */
    data object ConfirmCashCollection : DriverTripUiAction

    /** Closes the confirmation dialog without confirming anything. */
    data object DismissCashCollectionConfirm : DriverTripUiAction
}

