package dev.ridehailing.mobile.data.remote.dto

import kotlinx.serialization.Serializable

/**
 * CreateRide request wire DTO (TripContracts.cs CreateRideBody, A-W04-M01).
 * Carries only Rider-controlled ride intent; riderId/tripId/state/version/fare/Driver
 * never come from the client (backend derives Rider identity from auth context).
 */
@Serializable
data class CreateRideRequestDto(
    val pickup: GeoDto,
    val dropoff: GeoDto
)
