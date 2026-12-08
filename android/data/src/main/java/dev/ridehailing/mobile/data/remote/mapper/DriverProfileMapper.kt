package dev.ridehailing.mobile.data.remote.mapper

import dev.ridehailing.mobile.data.remote.dto.DriverProfileDto
import dev.ridehailing.mobile.data.remote.dto.DriverSelfProfileDto
import dev.ridehailing.mobile.domain.driver.DriverSelfProfile
import dev.ridehailing.mobile.domain.trip.DriverProfileSnapshot

/**
 * Maps Driver profile wire payloads to pure domain snapshots.
 *
 * Blank strings normalize to null (the UI renders "Đang cập nhật" or the
 * Driver's neutral header fallback), and an invalid rating aggregate throws
 * instead of producing a fabricated score. The repository then fails the read
 * and the surface hides/omits the identity rather than inventing one.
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

    /**
     * Maps the Driver's own profile. Blank identity/vehicle strings normalize
     * to null; rating aggregates keep the authority's null (Trip-owned values
     * are not present in driver_db) and an invalid aggregate fails closed.
     */
    fun toDomain(dto: DriverSelfProfileDto): DriverSelfProfile {
        require(dto.ratingAverage == null ||
            (dto.ratingAverage.isFinite() && dto.ratingAverage in 0.0..5.0)) {
            "Driver rating average is out of range."
        }
        require(dto.ratingCount == null || dto.ratingCount >= 0) {
            "Driver rating count must be non-negative."
        }
        require(dto.ratingAverage != null || (dto.ratingCount ?: 0) == 0) {
            "Driver rating count cannot exist without a rating average."
        }
        return DriverSelfProfile(
            driverId = dto.driverId,
            displayName = dto.displayName.normalized(),
            vehicleModel = dto.vehicleModel.normalized(),
            vehicleColor = dto.vehicleColor.normalized(),
            vehiclePlate = dto.vehiclePlate.normalized(),
            ratingAverage = dto.ratingAverage,
            ratingCount = dto.ratingCount,
        )
    }
}
