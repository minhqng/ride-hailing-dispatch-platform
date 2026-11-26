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

@Serializable
data class DriverOperationsQueryRequestDto(val operationIds: List<String>)

@Serializable
data class DriverOperationStatusDto(
    val operationId: String,
    val outcome: String,
    val tripId: String? = null,
    val reservationId: String? = null,
    val matchingRound: Int? = null,
    val expectedVersion: Int? = null,
    val correlationId: String? = null,
    val version: Int? = null
)

@Serializable
data class DriverOperationsQueryResponseDto(val results: List<DriverOperationStatusDto>)
