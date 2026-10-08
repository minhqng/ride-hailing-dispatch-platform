package dev.ridehailing.mobile.domain.map

/**
 * Domain-level geographic coordinate value object (pure Kotlin, ARCH-RH-001).
 * Isolates presentation and domain logic from third-party map SDK or Android framework Location models.
 */
data class GeoPoint(
    val latitude: Double,
    val longitude: Double
) {
    init {
        require(latitude in -90.0..90.0) { "Latitude must be between -90 and 90, got: $latitude" }
        require(longitude in -180.0..180.0) { "Longitude must be between -180 and 180, got: $longitude" }
    }
}
