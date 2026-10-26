package dev.ridehailing.mobile.presentation.rider.history

/**
 * User actions for the Rider trip-activity/history shell (D-W09-06).
 * Read-only shell: the only user action is an explicit refresh.
 */
sealed interface RiderTripHistoryUiAction {
    data object Refresh : RiderTripHistoryUiAction
}
