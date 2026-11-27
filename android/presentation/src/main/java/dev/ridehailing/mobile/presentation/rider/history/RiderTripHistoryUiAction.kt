package dev.ridehailing.mobile.presentation.rider.history

/**
 * User actions for the Rider trip-activity/history shell.
 * Refresh/list reads are server-derived; receipt and rating are optional
 * detail actions for one Trip.
 */
sealed interface RiderTripHistoryUiAction {
    /**
     * Explicit retry used only by the error surface. Normal history refreshes
     * automatically while the screen is visible, so this is not a permanent
     * manual-refresh affordance.
     */
    data object Refresh : RiderTripHistoryUiAction

    /**
     * Silent automatic refresh (entry/resume and the 30s visible-screen loop).
     * It keeps the current list, filters, pagination and any open receipt or
     * rating dialog on screen while the first server page is re-read.
     */
    data object AutoRefresh : RiderTripHistoryUiAction

    /** Appends the next server page using the retained opaque cursor. */
    data object LoadMore : RiderTripHistoryUiAction

    data class LoadReceipt(val tripId: String) : RiderTripHistoryUiAction
    data object DismissReceipt : RiderTripHistoryUiAction

    /** One rating per COMPLETED owned Trip; [tipMinor] defaults to no tip. */
    data class SubmitRating(
        val tripId: String,
        val stars: Int,
        val tipMinor: Long = 0L
    ) : RiderTripHistoryUiAction
}
