package dev.ridehailing.mobile.domain.location

/**
 * Capture configuration for driver location updates (docs/02 §7.5).
 *
 * Why these values are what they are — dispatch eligibility depends on them:
 * - Matching keeps a Driver eligible only while its last **device-captured**
 *   fix is inside the 60 s freshness window (`CandidateEligibility` compares
 *   `LocationCapturedAtUtc`, not the ingestion time). Capture must therefore
 *   keep producing genuinely new fixes with enough cadence that the window
 *   cannot expire while the Driver is online, including while stationary.
 * - [intervalMillis] = 15 s puts **four** fixes inside one 60 s window, so a
 *   single lost fix, a cold-start fix acquisition, or one slow upload still
 *   leaves a fresh-enough previous fix in the window.
 * - [minDistanceMeters] = 0 is deliberate:
 *   `LocationManager.requestLocationUpdates` withholds delivery until the
 *   device has moved that many metres, so any positive displacement gate
 *   silences a parked vehicle completely — capturedAt freezes and the Driver
 *   silently ages out of the window with no callback at all. Suppressing
 *   redundant stationary telemetry is the consumer's job ([BoundedLocationBuffer]
 *   conflates identical coordinates); the provider must not go quiet.
 * - [fastestIntervalMillis] = 5 s bounds the fastest cadence a future
 *   fused-style consumer may honour. The platform `LocationManager` path
 *   ignores it.
 */
data class LocationCaptureConfig(
    val intervalMillis: Long = 15_000L,
    val minDistanceMeters: Float = 0f,
    val fastestIntervalMillis: Long = 5_000L
) {
    init {
        require(intervalMillis > 0) { "intervalMillis must be positive, got: $intervalMillis" }
        require(minDistanceMeters >= 0f) { "minDistanceMeters must be non-negative, got: $minDistanceMeters" }
        require(fastestIntervalMillis in 1..intervalMillis) {
            "fastestIntervalMillis must be between 1 and intervalMillis ($intervalMillis), got: $fastestIntervalMillis"
        }
    }
}
