package dev.ridehailing.mobile.data.remote.mapper

import dev.ridehailing.mobile.data.remote.dto.DriverLocationDto
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.DriverLocationSnapshot

/**
 * Maps the Rider driver-location wire payload to the pure domain snapshot.
 *
 * Invalid or incomplete payloads throw instead of producing a fallback point:
 * the repository then fails the read and the Rider map hides the driver marker
 * rather than drawing a fabricated or default coordinate.
 */
object DriverLocationMapper {

    fun toDomain(dto: DriverLocationDto): DriverLocationSnapshot {
        require(dto.driverId.isNotBlank()) { "Driver location is missing driverId." }
        require(dto.latitude.isFinite() && dto.latitude in -90.0..90.0) {
            "Driver location latitude is out of range."
        }
        require(dto.longitude.isFinite() && dto.longitude in -180.0..180.0) {
            "Driver location longitude is out of range."
        }
        require(dto.accuracyMeters == null ||
            (dto.accuracyMeters.isFinite() && dto.accuracyMeters >= 0.0)) {
            "Driver location accuracy must be non-negative and finite."
        }
        return DriverLocationSnapshot(
            driverId = dto.driverId,
            point = GeoPoint(latitude = dto.latitude, longitude = dto.longitude),
            capturedAt = dto.capturedAt,
            accuracyMeters = dto.accuracyMeters,
            status = dto.status,
        )
    }
}
