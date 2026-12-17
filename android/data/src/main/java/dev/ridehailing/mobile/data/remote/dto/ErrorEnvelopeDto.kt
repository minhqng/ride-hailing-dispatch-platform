package dev.ridehailing.mobile.data.remote.dto

import kotlinx.serialization.Serializable

/**
 * Canonical remote error envelope wire DTO.
 * Verbatim alignment with ErrorEnvelope contract in TripContracts.cs.
 */
@Serializable
data class ErrorEnvelopeDto(
    val code: String,
    val message: String,
    val retryDirective: String,
    val resourceId: String? = null,
    val correlationId: String? = null
)
