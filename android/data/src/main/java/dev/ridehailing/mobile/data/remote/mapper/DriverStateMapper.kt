package dev.ridehailing.mobile.data.remote.mapper

import dev.ridehailing.mobile.data.remote.dto.DriverStateDto
import dev.ridehailing.mobile.domain.driver.DriverState
import dev.ridehailing.mobile.domain.driver.DriverStatus

/**
 * Maps the Driver state wire DTO to the pure domain value object (W05).
 * Unknown statuses fail closed with an exception rather than inventing a state.
 */
object DriverStateMapper {

    fun toDomain(dto: DriverStateDto): DriverState {
        require(dto.driverId.isNotBlank()) { "driverId must not be blank" }
        require(dto.version >= 0) { "version must be non-negative, got: ${dto.version}" }
        val status = when (dto.status.uppercase()) {
            "OFFLINE" -> DriverStatus.OFFLINE
            "AVAILABLE" -> DriverStatus.AVAILABLE
            "RESERVED" -> DriverStatus.RESERVED
            "ON_TRIP" -> DriverStatus.ON_TRIP
            else -> throw IllegalArgumentException("Unknown Driver status: ${dto.status}")
        }
        return DriverState(
            driverId = dto.driverId,
            status = status,
            version = dto.version,
            currentTripId = dto.currentTripId,
            currentReservationId = dto.currentReservationId,
            sessionEpoch = dto.sessionEpoch
        )
    }
}
