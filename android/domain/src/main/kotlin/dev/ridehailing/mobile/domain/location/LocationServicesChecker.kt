package dev.ridehailing.mobile.domain.location

/**
 * Domain port for checking whether system location services (GPS/network) are enabled on device (D-W04-03).
 * Keeps Android LocationManager out of :domain.
 */
interface LocationServicesChecker {
    suspend fun isLocationEnabled(): Boolean
}
