package dev.ridehailing.mobile.data.remote.dto

import kotlinx.serialization.Serializable

/**
 * Rider-scoped current-assignment device location
 * (`GET /rides/{tripId}/driver-location`).
 *
 * The backend emits this only while a live assignment exists. A missing
 * location is a 404 `DRIVER_LOCATION_UNAVAILABLE`, never a body with default
 * coordinates, so every field except the optional server metadata is required.
 */
@Serializable
data class DriverLocationDto(
    val driverId: String,
    val latitude: Double,
    val longitude: Double,
    val capturedAt: String? = null,
    val accuracyMeters: Double? = null,
    val status: String? = null,
)
