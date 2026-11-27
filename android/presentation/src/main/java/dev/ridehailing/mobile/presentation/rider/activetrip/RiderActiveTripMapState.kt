package dev.ridehailing.mobile.presentation.rider.activetrip

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.DriverLocationSnapshot

/**
 * Map-only overlay state for the Rider active trip.
 *
 * [routePoints] stays empty until the authenticated routing read succeeds, so
 * the map can show pickup/dropoff markers without a fabricated straight line.
 * [driverLocation] is non-null only after a real 200 driver-location response;
 * 404 and every error hide the dot instead of substituting a point.
 */
data class RiderActiveTripMapState(
    val routePoints: List<GeoPoint> = emptyList(),
    val routeState: RiderTripRouteState = RiderTripRouteState.Idle,
    val driverLocation: DriverLocationSnapshot? = null,
)

enum class RiderTripRouteState {
    Idle,
    Loading,
    Loaded,
    Unavailable,
}
