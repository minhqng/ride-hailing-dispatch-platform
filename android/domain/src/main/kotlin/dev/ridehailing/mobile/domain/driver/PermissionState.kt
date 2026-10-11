package dev.ridehailing.mobile.domain.driver

/**
 * Precision level granted by the user or OS.
 */
enum class LocationPrecision {
    APPROXIMATE,
    PRECISE
}

/**
 * Domain representation of runtime location permission state (D-W04-01, D-W04-02).
 * Distinguishes not-yet-requested from permanently denied using request history.
 */
sealed interface PermissionState {
    data object NotDetermined : PermissionState
    data object Denied : PermissionState
    data object PermanentlyDenied : PermissionState
    data class Granted(val precision: LocationPrecision) : PermissionState
}
