package dev.ridehailing.mobile.data.remote.dto

import kotlinx.serialization.Serializable

/**
 * Remote DTO representing geographic coordinate wire transfer (TripContracts.cs GeoDto).
 */
@Serializable
data class GeoDto(
    val latitude: Double,
    val longitude: Double,
    val label: String? = null
)

/**
 * Remote DTO representing fare calculation wire transfer (TripContracts.cs FareDto).
 */
@Serializable
data class FareDto(
    val amountMinor: Long,
    val currency: String,
    val priceVersion: String,
    val frozenAt: String
)

/**
 * Canonical remote trip snapshot wire DTO (TripContracts.cs TripSnapshotDto).
 * Matches Member A's published API contract on origin/feature/A-W04-trip-authority
 * and supports the five canonical Rider development fixtures from origin/feature/A-W03-trip-foundation.
 */
@Serializable
data class TripSnapshotDto(
    val tripId: String,
    val state: String,
    val statusVersion: Long,
    val pickup: GeoDto,
    val dropoff: GeoDto,
    val fare: FareDto? = null,
    val fareSnapshot: FareDto? = null,
    val matchingRound: Int = 0,
    val createdAt: String,
    val lastUpdatedAt: String
) {
    /**
     * Resolves the active fare object regardless of whether wire uses A-W04 'fare'
     * or A-W03 fixture 'fareSnapshot' nomenclature.
     */
    val resolvedFare: FareDto?
        get() = fare ?: fareSnapshot
}
