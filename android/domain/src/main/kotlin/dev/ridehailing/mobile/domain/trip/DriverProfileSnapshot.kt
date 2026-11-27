package dev.ridehailing.mobile.domain.trip

/**
 * Rider-visible Driver profile for the current Trip assignment
 * (`GET /rides/{tripId}/driver-profile`).
 *
 * Every personal/vehicle field is nullable because the authority never
 * invents what a Driver has not configured. [ratingAverage]/[ratingCount] are
 * Trip-owned aggregates; `ratingAverage == null` means there is no rating yet,
 * not a zero score. A missing profile is represented by a null repository
 * result (HTTP 404), never by a fake name or plate.
 */
data class DriverProfileSnapshot(
    val driverId: String,
    val displayName: String? = null,
    val vehicleModel: String? = null,
    val vehicleColor: String? = null,
    val vehiclePlate: String? = null,
    val ratingAverage: Double? = null,
    val ratingCount: Int = 0,
)
