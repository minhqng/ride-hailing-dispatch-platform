package dev.ridehailing.mobile.data.remote.mapper

import dev.ridehailing.mobile.data.remote.dto.PickupVerifyErrorDto
import dev.ridehailing.mobile.data.remote.dto.PickupVerifyResponseDto
import dev.ridehailing.mobile.domain.trip.PickupVerificationError
import dev.ridehailing.mobile.domain.trip.PickupVerificationException
import dev.ridehailing.mobile.domain.trip.PickupVerificationReceipt
import dev.ridehailing.mobile.domain.trip.toAppError
import kotlinx.serialization.json.Json

/**
 * Maps the Driver Pickup PIN verify endpoint to typed domain outcomes.
 *
 * Wire codes are authoritative; HTTP status is used only when no error envelope
 * is parseable, so a present envelope can never be misread as a wrong PIN.
 */
object PickupVerificationMapper {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun toDomain(dto: PickupVerifyResponseDto): PickupVerificationReceipt =
        PickupVerificationReceipt(
            verified = dto.verified,
            challengeId = dto.challengeId,
            state = dto.state
        )

    fun toFailure(
        statusCode: Int,
        rawBody: String?,
        resourceId: String? = null
    ): PickupVerificationException {
        val envelope = parse(rawBody)
        val code = envelope?.code
        val message = envelope?.message
            ?.takeIf { it.isNotBlank() }
            ?: "Pickup verification is unavailable."

        val reason: PickupVerificationError = when {
            code == "PICKUP_PIN_INVALID" || (code == null && statusCode == 400) ->
                PickupVerificationError.InvalidPin(envelope?.remainingAttempts)
            code == "PICKUP_PIN_LOCKED" || (code == null && statusCode == 423) ->
                PickupVerificationError.Locked(envelope?.retryAfterSeconds)
            code == "PICKUP_CHALLENGE_EXPIRED" || (code == null && statusCode == 410) ->
                PickupVerificationError.Expired
            code == "PICKUP_CHALLENGE_REVOKED" ->
                PickupVerificationError.Revoked
            code == "STALE_ASSIGNMENT" || code == "PICKUP_CHALLENGE_INACTIVE" ||
                (code == null && statusCode == 409) ->
                PickupVerificationError.StaleAssignment(envelope?.resourceId ?: resourceId)
            code == "PICKUP_CHALLENGE_NOT_FOUND" || (code == null && statusCode == 404) ->
                PickupVerificationError.NotFound
            else -> PickupVerificationError.Unavailable(message)
        }

        return PickupVerificationException(
            reason = reason,
            error = reason.toAppError(envelope?.resourceId ?: resourceId),
            wireCode = code
        )
    }

    private fun parse(rawBody: String?): PickupVerifyErrorDto? {
        if (rawBody.isNullOrBlank()) return null
        return try {
            json.decodeFromString(PickupVerifyErrorDto.serializer(), rawBody)
        } catch (_: Exception) {
            null
        }
    }
}
