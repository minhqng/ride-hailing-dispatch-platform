package dev.ridehailing.mobile.data.remote.dto

import kotlinx.serialization.Serializable

@Serializable
data class DriverOfferDto(
    val tripId: String,
    val reservationId: String,
    val matchingRound: Int,
    val driverVersion: Int,
    val correlationId: String,
    val expiresAt: String,
    val state: String
)

@Serializable
data class CurrentDriverOfferResponseDto(
    val outcome: String,
    val offer: DriverOfferDto? = null,
    val serverTime: String? = null
)

@Serializable
data class DriverOfferRejectRequestDto(
    val reservationId: String,
    val matchingRound: Int,
    val expectedVersion: Int,
    val correlationId: String,
    val reason: String
)

@Serializable
data class DriverOfferRejectResponseDto(
    val outcome: String,
    val statusVersion: Long? = null,
    val serverTime: String? = null
)
