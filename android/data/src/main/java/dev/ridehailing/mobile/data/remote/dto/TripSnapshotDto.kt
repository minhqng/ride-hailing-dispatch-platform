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
 *
 * A-W05 extends the wire shape with the current assignment reference
 * ([assignedDriverId]/[reservationId], both null when no assignment is current)
 * plus the Trip-side payment authorization flag ([isPaymentAuthorized]).
 * All three default so legacy W04 payloads without those fields still parse;
 * [HttpClientFactory.defaultJson] keeps `ignoreUnknownKeys = true` so future
 * slices (rescue/pickup/saga summaries) never break this DTO.
 * Assignment fields are read-only to Rider; the internal payment operation key
 * is never exposed on this contract.
 */
@Serializable
data class TripSnapshotDto(
    val tripId: String,
    val state: String,
    val statusVersion: Long,
    val pickup: GeoDto,
    val dropoff: GeoDto,
    /** Ordered intermediate stops; absent/[] keeps old payloads valid. */
    val stops: List<GeoDto> = emptyList(),
    val fare: FareDto? = null,
    val fareSnapshot: FareDto? = null,
    val matchingRound: Int = 0,
    val assignedDriverId: String? = null,
    val reservationId: String? = null,
    val isPaymentAuthorized: Boolean = false,
    val createdAt: String,
    val lastUpdatedAt: String,
    val matchingStage: String? = null,
    val matchingStatus: String? = null,
    val paymentStatus: String? = null,
    /**
     * Payment-saga capture outcome unresolved for the current round. Reported
     * for every payment method, including CASH, where it must never be
     * suppressed by the attestation state. Defaults to false for older payloads.
     */
    val reviewRequired: Boolean = false,
    // A-W12 optional current-assignment pickup metadata. Absent values stay
    // null; the clear PIN is deliberately absent from this snapshot contract.
    val pickupChallengeId: String? = null,
    val pickupVerificationState: String? = null,
    val pickupPinExpiresAt: String? = null,
    val serviceTier: String? = null,
    val paymentMethod: String? = null,
    val arrivedAt: String? = null,
    val completedAt: String? = null,
    val cashCollected: Boolean = false,
    val cashCollectedAt: String? = null,
    /** Internal mock PSP (sandbox) payment truth; absent means "not paid". */
    val onlinePaid: Boolean = false,
    val onlinePaidAt: String? = null,
    val cashCollection: DriverCashCollectionFactDto? = null
) {
    /**
     * Resolves the active fare object regardless of whether wire uses A-W04 'fare'
     * or A-W03 fixture 'fareSnapshot' nomenclature.
     */
    val resolvedFare: FareDto?
        get() = fare ?: fareSnapshot
}
