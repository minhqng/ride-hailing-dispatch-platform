package dev.ridehailing.mobile.domain.driver

/**
 * Domain representation of authoritative Driver aggregate state (D-W05-01, D-W05-06).
 *
 * Classification: FROZEN_FIXTURE_DOMAIN_SHAPE
 * Shape source: Member B DriverStateContract (DriverId, Status, Version, CurrentTripId?, CurrentReservationId?).
 *
 * Invariants:
 * - [driverId] must be non-blank.
 * - [version] must be non-negative and monotonically increments on legal server state transitions.
 * - [currentTripId] and [currentReservationId] are present only when assigned to an active trip/reservation.
 * - This is a pure domain value object, NOT an HTTP response DTO.
 */
data class DriverState(
    val driverId: String,
    val status: DriverStatus,
    val version: Int,
    val currentTripId: String? = null,
    val currentReservationId: String? = null
) {
    init {
        require(driverId.isNotBlank()) { "driverId must not be blank" }
        require(version >= 0) { "version must be non-negative, got: $version" }
    }
}
