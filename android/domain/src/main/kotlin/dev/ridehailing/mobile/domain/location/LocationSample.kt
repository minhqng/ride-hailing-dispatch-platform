package dev.ridehailing.mobile.domain.location

/**
 * Domain location sample model (D-W04-04, docs/02 §7.5).
 *
 * Invariants:
 * - Coordinates are strictly finite and within standard geographic bounds.
 * - [capturedAt] is positive epoch timestamp in milliseconds.
 * - [deviceSessionId] remains stable for the duration of one tracking session.
 * - [sequenceNo] is monotonic within one tracking session.
 * - [messageId] uniquely identifies this physical sample.
 * - This is NOT a Member B wire DTO.
 */
data class LocationSample(
    val messageId: String,
    val deviceSessionId: String,
    val sequenceNo: Long,
    val latitude: Double,
    val longitude: Double,
    val capturedAt: Long,
    val accuracyMeters: Float? = null,
    val sessionEpoch: Long = 0
) {
    init {
        require(!latitude.isNaN() && !latitude.isInfinite() && latitude in -90.0..90.0) {
            "Latitude must be finite and within [-90.0, 90.0], got: $latitude"
        }
        require(!longitude.isNaN() && !longitude.isInfinite() && longitude in -180.0..180.0) {
            "Longitude must be finite and within [-180.0, 180.0], got: $longitude"
        }
        require(messageId.isNotBlank()) { "messageId must not be blank" }
        require(deviceSessionId.isNotBlank()) { "deviceSessionId must not be blank" }
        require(sequenceNo >= 0) { "sequenceNo must be non-negative, got: $sequenceNo" }
        require(sessionEpoch >= 0) { "sessionEpoch must be non-negative" }
        require(capturedAt > 0) { "capturedAt must be positive epoch timestamp ms, got: $capturedAt" }
        accuracyMeters?.let {
            require(!it.isNaN() && !it.isInfinite() && it >= 0f) {
                "accuracyMeters must be non-negative and finite, got: $it"
            }
        }
    }
}
