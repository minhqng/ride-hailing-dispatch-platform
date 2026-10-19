package dev.ridehailing.mobile.domain.driver

/**
 * Domain representation of authoritative Driver aggregate state (D-W05-01, D-W05-06).
 *
 * Classification: FROZEN_FIXTURE_DOMAIN_SHAPE
 * Shape source: Member B DriverStateContract (DriverId, Status, Version, CurrentTripId?,
 * CurrentReservationId?) plus the W07 session-epoch wire extension (R1 chain): the server
 * grants each device session a strictly increasing [sessionEpoch] and every state response
 * carries the current one.
 *
 * Invariants:
 * - [driverId] must be non-blank.
 * - [version] must be non-negative and monotonically increments on legal server state transitions.
 * - [currentTripId] and [currentReservationId] are present only when assigned to an active trip/reservation.
 * - [sessionEpoch] is the server's authoritative grant epoch for this device session
 *   (0 = the wire carried no epoch, legacy clients). Presentation compares it with the
 *   durably adopted grant (DriverSessionGrants) to surface server-side rotations.
 * - This is a pure domain value object, NOT an HTTP response DTO.
 */
data class DriverState(
    val driverId: String,
    val status: DriverStatus,
    val version: Int,
    val currentTripId: String? = null,
    val currentReservationId: String? = null,
    val sessionEpoch: Long = 0
) {
    init {
        require(driverId.isNotBlank()) { "driverId must not be blank" }
        require(version >= 0) { "version must be non-negative, got: $version" }
        require(sessionEpoch >= 0) { "sessionEpoch must be non-negative, got: $sessionEpoch" }
    }
}
