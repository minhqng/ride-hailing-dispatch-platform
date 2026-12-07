package dev.ridehailing.mobile.presentation.rider.home

/**
 * Screen UiActions for Rider Home shell (D-W03-M01).
 */
sealed interface RiderHomeUiAction {
    /**
     * Explicit retry used only by the error surface. Normal content refreshes
     * automatically while the screen is STARTED, so this is not a permanent
     * manual-refresh affordance.
     */
    data object Refresh : RiderHomeUiAction

    /**
     * Silent automatic refresh (entry/resume and the 10s lifecycle loop).
     * Keeps the settled content on screen while the canonical read runs and is
     * ignored while another automatic read is in flight.
     */
    data object AutoRefresh : RiderHomeUiAction

    data object DismissError : RiderHomeUiAction

    /** Explicit logout/account-switch entry; delegates to the single auth owner. */
    data object EndSession : RiderHomeUiAction

    /**
     * Requests one real device fix for the map hero. Entry points are the
     * lifecycle resume and the explicit permission/retry buttons; denial or a
     * missing fix becomes an honest location state, never a default point.
     */
    data object RefreshLocation : RiderHomeUiAction

    /**
     * Explicit recenter request. A successful real fix is marked as recentered
     * so the UI can show the "Đã về vị trí hiện tại" chip; passive refreshes
     * never carry that claim.
     */
    data object RecenterLocation : RiderHomeUiAction

    /**
     * Highlights one real booking tier in the Home service row. Values outside
     * [dev.ridehailing.mobile.presentation.rider.booking.RiderBookingInput.serviceTiers]
     * are ignored; this action never creates a fare or a booking.
     */
    data class SelectServiceTier(val tier: String) : RiderHomeUiAction

    /** Explicit retry for the scheduled-ride card after a read failure. */
    data object RefreshScheduledRides : RiderHomeUiAction

    /** Cancels one server-listed scheduled ride, then re-reads the list. */
    data class CancelScheduledRide(val scheduledRideId: String) : RiderHomeUiAction
}
