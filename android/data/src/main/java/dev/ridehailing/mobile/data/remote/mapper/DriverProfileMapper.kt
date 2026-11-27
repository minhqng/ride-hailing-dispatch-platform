package dev.ridehailing.mobile.data.remote.mapper

import dev.ridehailing.mobile.data.remote.dto.DriverProfileDto
import dev.ridehailing.mobile.domain.trip.DriverProfileSnapshot

/**
 * Maps the Rider driver-profile wire payload to the pure domain snapshot.
 *
 * Blank strings normalize to null (the UI renders "Đang cập nhật"), and an
 * invalid rating aggregate throws instead of producing a fabricated score.
 * The repository then fails the read and the Rider screen hides the profile.
 */
object DriverProfileMapper {

    fun toDomain(dto: DriverProfileDto): DriverProfileSnapshot {
        require(dto.driverId.isNotBlank()) { "Driver profile is missing driverId." }
        require(dto.ratingCount >= 0) { "Driver rating count must be non-negative." }
        require(dto.ratingAverage == null ||
            (dto.ratingAverage.isFinite() && dto.ratingAverage in 0.0..5.0)) {
            "Driver rating average is out of range."
        }
        require(dto.ratingAverage != null || dto.ratingCount == 0) {
            "Driver rating count cannot exist without a rating average."
        }
        return DriverProfileSnapshot(
            driverId = dto.driverId,
            displayName = dto.displayName.normalized(),
            vehicleModel = dto.vehicleModel.normalized(),
            vehicleColor = dto.vehicleColor.normalized(),
            vehiclePlate = dto.vehiclePlate.normalized(),
            ratingAverage = dto.ratingAverage,
            ratingCount = dto.ratingCount,
        )
    }

    private fun String?.normalized(): String? =
        this?.trim()?.takeIf { it.isNotEmpty() }
}
