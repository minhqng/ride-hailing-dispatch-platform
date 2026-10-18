package dev.ridehailing.mobile.data.remote.dto

import kotlinx.serialization.Serializable

/**
 * Driver state wire DTO (DriverEndpoints.cs DriverStateContract, W05).
 * Driver identity is never carried here; the backend derives it from auth context.
 */
@Serializable
data class DriverStateDto(
    val driverId: String,
    val status: String,
    val version: Int,
    val currentTripId: String? = null,
    val currentReservationId: String? = null
)

/**
 * GoOnline request wire DTO (DriverEndpoints.cs GoOnlineBody, W05).
 * Carries the authorizing location fix; driverId comes from auth context.
 */
@Serializable
data class GoOnlineRequestDto(
    val deviceSessionId: String,
    val sequenceNo: Long,
    val messageId: String,
    val lat: Double,
    val lon: Double,
    val capturedAt: String,
    val accuracyMeters: Double? = null
)

/**
 * GoOffline request wire DTO (DriverEndpoints.cs GoOfflineBody, W05).
 */
@Serializable
data class GoOfflineRequestDto(
    val deviceSessionId: String,
    val sequenceNo: Long,
    val messageId: String
)

/**
 * Location upload response wire DTO (DriverEndpoints.cs location result, W05).
 */
@Serializable
data class LocationUploadResponseDto(
    val code: String,
    val state: DriverStateDto? = null
)

/**
 * Location upload request wire DTO (DriverEndpoints.cs LocationBody, W05).
 */
@Serializable
data class LocationUploadRequestDto(
    val deviceSessionId: String,
    val sequenceNo: Long,
    val messageId: String,
    val lat: Double,
    val lon: Double,
    val capturedAt: String,
    val accuracyMeters: Double? = null
)
