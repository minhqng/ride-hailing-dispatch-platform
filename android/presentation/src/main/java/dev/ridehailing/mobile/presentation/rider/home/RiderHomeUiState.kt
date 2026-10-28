package dev.ridehailing.mobile.presentation.rider.home

/**
 * Screen UiState for Rider Home shell (D-W03-M01).
 * Represents distinct lifecycle states of the Rider Home screen.
 */
sealed interface RiderHomeUiState {
    data object Loading : RiderHomeUiState

    data class Content(
        val activeTripId: String? = null,
        val activeTripState: String? = null,
        val isCheckingActiveTrip: Boolean = false,
        val statusMessage: String? = null,
        /** Sign-out is delegated to the auth owner and still in flight. */
        val isSigningOut: Boolean = false
    ) : RiderHomeUiState

    data class Error(
        val message: String
    ) : RiderHomeUiState
}
