package dev.ridehailing.mobile.data.remote.dto

import kotlinx.serialization.Serializable

/**
 * Canonical remote error envelope wire DTO (docs/01 §8.3, docs/05D §7.2 D-W03-02).
 * Verbatim alignment with Member A's published ErrorEnvelope contract in TripContracts.cs.
 */
@Serializable
data class ErrorEnvelopeDto(
    val code: String,
    val message: String,
    val retryDirective: String,
    val resourceId: String? = null,
    val correlationId: String? = null
)
