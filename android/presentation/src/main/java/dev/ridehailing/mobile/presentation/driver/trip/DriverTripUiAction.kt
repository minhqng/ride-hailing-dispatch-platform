package dev.ridehailing.mobile.presentation.driver.trip

/**
 * Driver Trip UI actions (docs/05D §14.2).
 */
sealed interface DriverTripUiAction {
    data object StartRide : DriverTripUiAction
    data object CompleteRide : DriverTripUiAction
    data object Refresh : DriverTripUiAction
    data object ReconcileUnknown : DriverTripUiAction
    data class DriverGoOffline(val onComplete: () -> Unit = {}) : DriverTripUiAction
    /** Placeholder challenge verification seam (D-W10-02, W12 owns live PIN challenge) */
    data class VerifyPickupMock(val challengeId: String) : DriverTripUiAction
}

