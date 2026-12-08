package dev.ridehailing.mobile.presentation.rider.activetrip

/**
 * Screen UiActions for the Rider active-trip experience (A-W05-M02).
 * Refresh is an explicit user event delegated to the ViewModel; recomposition
 * never triggers network requests.
 */
sealed interface RiderActiveTripUiAction {
    data object RequestCancel : RiderActiveTripUiAction
    data object ConfirmCancel : RiderActiveTripUiAction
    data object DismissCancel : RiderActiveTripUiAction
    data object Poll : RiderActiveTripUiAction
    // Sandbox PSP: start opens the checkout URL; each poll tick reads the
    // session status. The screen only drives the 2s tick while resumed.
    data object StartSandboxPayment : RiderActiveTripUiAction
    data object PollSandboxPayment : RiderActiveTripUiAction
    data object SandboxCheckoutUnavailable : RiderActiveTripUiAction
    // ON_STOP: reset the client-only sandbox observation so no spinner survives
    // the return from the browser.
    data object SandboxScreenStopped : RiderActiveTripUiAction
    // Notification is only an invalidation hint; status/assignment never come from its payload.
    data class ResourceInvalidated(val tripId: String) : RiderActiveTripUiAction
    data object Refresh : RiderActiveTripUiAction
    data object DismissError : RiderActiveTripUiAction
    data object PollChatUnread : RiderActiveTripUiAction
    data object ClearChatUnread : RiderActiveTripUiAction
}
