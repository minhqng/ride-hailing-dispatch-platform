package dev.ridehailing.mobile.data.remote.dto

import kotlinx.serialization.Serializable

/**
 * Driver state wire DTO (DriverEndpoints.cs DriverStateContract, W05).
 *
 * Unlike the command request DTOs below, the RESPONSE carries the backend's
 * authoritative `driverId` and every consumer treats it as the owning identity
 * (DriverStateMapper requires it non-blank and RealDriverRepository binds the
 * durable lifecycle session to it). Request DTOs keep auth-derived identity:
 * the backend derives the caller from auth context and ignores any client-claimed
 * driver id, so this response field is evidence, not an input contract.
 */
@Serializable
data class DriverStateDto(
    val driverId: String,
    val status: String,
    val version: Int,
    val currentTripId: String? = null,
    val currentReservationId: String? = null,
    val sessionEpoch: Long = 0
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
    val accuracyMeters: Double? = null,
    val sessionEpoch: Long = 0
)

/**
 * GoOffline request wire DTO (DriverEndpoints.cs GoOfflineBody, W05).
 */
@Serializable
data class GoOfflineRequestDto(
    val deviceSessionId: String,
    val sequenceNo: Long,
    val messageId: String,
    val sessionEpoch: Long = 0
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
    val accuracyMeters: Double? = null,
    val sessionEpoch: Long = 0
)

@Serializable
data class SessionRecoveryRequestDto(val requestId: String, val expectedEpoch: Long, val expectedVersion: Int)

@Serializable
data class SessionGrantDto(val requestId: String, val sessionId: String, val epoch: Long)
