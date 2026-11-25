package dev.ridehailing.mobile.data.remote.dto

import kotlinx.serialization.Serializable

@Serializable
data class DriverAcceptRequestDto(
    val operationId: String,
    val reservationId: String,
    val matchingRound: Int,
    val expectedVersion: Int,
    val correlationId: String
)

@Serializable
data class DriverAcceptResponseDto(val outcome: String, val version: Int? = null)
