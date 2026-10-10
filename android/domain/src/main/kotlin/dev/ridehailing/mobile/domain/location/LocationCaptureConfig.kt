package dev.ridehailing.mobile.domain.location

/**
 * Capture configuration for driver location updates (docs/02 §7.5).
 */
data class LocationCaptureConfig(
    val intervalMillis: Long = 5000L,
    val minDistanceMeters: Float = 5.0f,
    val fastestIntervalMillis: Long = 2000L
) {
    init {
        require(intervalMillis > 0) { "intervalMillis must be positive, got: $intervalMillis" }
        require(minDistanceMeters >= 0f) { "minDistanceMeters must be non-negative, got: $minDistanceMeters" }
        require(fastestIntervalMillis in 1..intervalMillis) {
            "fastestIntervalMillis must be between 1 and intervalMillis ($intervalMillis), got: $fastestIntervalMillis"
        }
    }
}
