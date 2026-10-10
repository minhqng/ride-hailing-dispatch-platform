package dev.ridehailing.mobile.domain.driver

import dev.ridehailing.mobile.domain.location.LocationSample

/**
 * Composite domain state of mobile platform capabilities (D-W04-01).
 *
 * Invariants:
 * - Dimensional separation: permission, system service, and tracking states are independent.
 * - Platform state does NOT mutate or represent server-authoritative Driver status.
 */
data class DriverPlatformState(
    val permissionState: PermissionState = PermissionState.NotDetermined,
    val locationServiceState: LocationServiceState = LocationServiceState.Disabled,
    val trackingState: TrackingState = TrackingState.Stopped,
    val lastKnownSample: LocationSample? = null
)
