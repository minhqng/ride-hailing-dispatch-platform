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
 */
@Serializable
data class CreateRideRequestDto(
    val pickup: GeoDto,
    val dropoff: GeoDto,
    val serviceTier: String? = null,
    val paymentMethod: String? = null
)
