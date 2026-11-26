package dev.ridehailing.mobile.presentation.rider.history

/**
 * User actions for the Rider trip-activity/history shell.
 * Refresh/list reads are server-derived; receipt and rating are optional
 * detail actions for one Trip.
 */
sealed interface RiderTripHistoryUiAction {
    data object Refresh : RiderTripHistoryUiAction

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
