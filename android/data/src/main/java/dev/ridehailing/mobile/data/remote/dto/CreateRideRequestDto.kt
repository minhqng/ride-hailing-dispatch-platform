package dev.ridehailing.mobile.data.remote.dto

import kotlinx.serialization.Serializable

/**
 * CreateRide request wire DTO (TripContracts.cs CreateRideBody, A-W04-M01).
 * Carries only Rider-controlled ride intent; riderId/tripId/state/version/fare/Driver
 * never come from the client (backend derives Rider identity from auth context).
 *
 * [serviceTier]/[paymentMethod] are optional parity additions. Null means the
 * field is omitted, preserving the legacy MOTORBIKE/CASH contract for old
 * backends and fixture wiring.
 *
 * [quoteId]/[promoCode] redeem a server-owned price lock. When both are null
 * the backend re-prices exactly as before, so legacy callers are unchanged.
 */
@Serializable
data class CreateRideRequestDto(
    val pickup: GeoDto,
    val dropoff: GeoDto,
    /** Ordered intermediate stops; empty keeps the legacy two-point request. */
    val stops: List<GeoDto> = emptyList(),
    val serviceTier: String? = null,
    val paymentMethod: String? = null,
    val quoteId: String? = null,
    val promoCode: String? = null
)
