package dev.ridehailing.mobile.data.remote.mapper

import dev.ridehailing.mobile.data.remote.dto.TripSnapshotDto
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.TripSnapshot

/**
 * Maps remote [TripSnapshotDto] to pure domain [TripSnapshot].
 * Ensures no framework or network metadata leaks into the domain layer (ARCH-RH-001).
 */
object TripSnapshotMapper {
    fun toDomain(dto: TripSnapshotDto): TripSnapshot {
        val fare = dto.resolvedFare
        return TripSnapshot(
            tripId = dto.tripId,
            state = dto.state,
            statusVersion = dto.statusVersion,
            pickup = GeoPoint(
                latitude = dto.pickup.latitude,
                longitude = dto.pickup.longitude
            ),
            dropoff = GeoPoint(
                latitude = dto.dropoff.latitude,
                longitude = dto.dropoff.longitude
            ),
            fareAmountMinor = fare?.amountMinor ?: 0L,
            fareCurrency = fare?.currency ?: "VND",
            matchingRound = dto.matchingRound,
            createdAt = dto.createdAt,
            lastUpdatedAt = dto.lastUpdatedAt
        )
    }
}
