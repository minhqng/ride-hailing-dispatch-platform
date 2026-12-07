package dev.ridehailing.mobile.presentation.rider.home

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.ScheduledRide
import dev.ridehailing.mobile.presentation.rider.booking.RiderBookingInput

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
        val isSigningOut: Boolean = false,
        /**
         * Commercial parity tier currently highlighted in the Home sheet.
         * It uses the same canonical values as the booking form; it is UI
         * selection state only and never a fare/ETA claim.
         */
        val selectedServiceTier: String = RiderBookingInput.MOTORBIKE
    ) : RiderHomeUiState {
        /**
         * True only while the canonical Trip snapshot is in the server-owned
         * matching state. Drives the radar/pulse and the "Đang tìm tài xế"
         * card; it is never inferred from a local timer or driver count.
         */
        val isMatchingTrip: Boolean
            get() = activeTripState?.uppercase() == "MATCHING"
    }

    data class Error(
        val message: String
    ) : RiderHomeUiState
}

/**
 * Server-owned scheduled rides shown on Home. Only PENDING rows from
 * `GET /rides/scheduled` are rendered; failures stay inline and never replace
 * the rest of the Home content.
 */
data class RiderHomeScheduledUiState(
    val rides: List<ScheduledRide> = emptyList(),
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val cancellingRideId: String? = null
) {
    val pendingRides: List<ScheduledRide>
        get() = rides.filter { it.status.equals("PENDING", ignoreCase = true) }
}

/**
 * Rider device-fix state for the Home map hero. [Available] carries only a
 * real provider fix; denied/unavailable never substitute a demo coordinate.
 */
sealed interface RiderHomeLocationState {
    data object Idle : RiderHomeLocationState
    data object Locating : RiderHomeLocationState

    /**
     * A real device fix. [label] is a reverse-geocoded city/place name when
     * the real geocoder answered; it is null rather than a fabricated name.
     * [isRecentered] is true only after an explicit recenter that produced
     * this fix, never after a passive lifecycle refresh. [recenterToken]
     * changes per explicit recenter so the UI can show the confirmation chip
     * again on every real recenter.
     */
    data class Available(
        val point: GeoPoint,
        val label: String? = null,
        val isRecentered: Boolean = false,
        val recenterToken: Long = 0L
    ) : RiderHomeLocationState

    data class PermissionDenied(val message: String) : RiderHomeLocationState
    data class Unavailable(val message: String) : RiderHomeLocationState
}
