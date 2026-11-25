package dev.ridehailing.mobile.data.remote.dto

import kotlinx.serialization.Serializable

/**
 * Rider-readable current-assignment PickupChallenge wire DTO
 * (`GET /rides/{tripId}/pickup-challenge`, A-W12-M07).
 *
 * The clear [pin] is an in-memory UI secret. It must never be logged,
 * persisted in DataStore or copied into a Trip snapshot DTO.
 */
@Serializable
data class PickupChallengeDto(
    val challengeId: String,
    val pin: String,
    val expiresAt: String,
    val state: String
)
