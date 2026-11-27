package dev.ridehailing.mobile.domain.trip

import dev.ridehailing.mobile.domain.map.GeoPoint

/**
 * Current assignment's device location, read-only from
 * `GET /rides/{tripId}/driver-location` (Rider auth).
 *
 * [capturedAt]/[accuracyMeters]/[status] are server-provided and optional.
 * A missing location is represented by a null repository result (HTTP 404),
 * never by a default or demo coordinate.
 */
data class DriverLocationSnapshot(
    val driverId: String,
    val point: GeoPoint,
    val capturedAt: String? = null,
    val accuracyMeters: Double? = null,
    val status: String? = null,
)
