package dev.ridehailing.mobile.data.remote.mapper

import dev.ridehailing.mobile.data.remote.dto.PickupVerifyResponseDto
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.trip.PickupVerificationError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wire-to-domain proofs for the Driver Pickup PIN verify endpoint
 * (`POST /driver/rides/{tripId}/pickup/verify`). No network: raw envelopes are
 * copied verbatim from `PickupChallengeEndpoints.cs`.
 */
class PickupVerificationMapperTest {

    @Test
    fun `verified acknowledgement maps challenge and state`() {
        val receipt = PickupVerificationMapper.toDomain(
            PickupVerifyResponseDto(
                verified = true,
                challengeId = "challenge-1",
                state = "VERIFIED"
            )
        )

        assertTrue(receipt.verified)
        assertEquals("challenge-1", receipt.challengeId)
        assertEquals("VERIFIED", receipt.state)
    }

    @Test
    fun `400 pickup pin invalid keeps server remaining attempts`() {
        val failure = PickupVerificationMapper.toFailure(
            statusCode = 400,
            rawBody = """
                {"code":"PICKUP_PIN_INVALID","message":"The pickup PIN is incorrect.",
                 "retryDirective":"RETRY_SAME_COMMAND","remainingAttempts":2,
                 "resourceId":"trip-1","correlationId":"c-1"}
            """.trimIndent()
        )

        assertEquals("PICKUP_PIN_INVALID", failure.wireCode)
        assertEquals(PickupVerificationError.InvalidPin(2), failure.reason)
        assertTrue(failure.error is AppError.Validation)
    }

    @Test
    fun `423 pickup pin locked keeps retry-after seconds`() {
        val failure = PickupVerificationMapper.toFailure(
            statusCode = 423,
            rawBody = """
                {"code":"PICKUP_PIN_LOCKED","message":"Too many incorrect attempts; wait before retrying.",
                 "retryDirective":"REFRESH_RESOURCE","retryAfterSeconds":30,
                 "resourceId":"trip-1","correlationId":"c-2"}
            """.trimIndent()
        )

        assertEquals("PICKUP_PIN_LOCKED", failure.wireCode)
        assertEquals(PickupVerificationError.Locked(30), failure.reason)
    }

    @Test
    fun `410 challenge outcomes map expired and revoked distinctly`() {
        val expired = PickupVerificationMapper.toFailure(
            statusCode = 410,
            rawBody = """{"code":"PICKUP_CHALLENGE_EXPIRED","message":"Expired","retryDirective":"REFRESH_RESOURCE"}"""
        )
        val revoked = PickupVerificationMapper.toFailure(
            statusCode = 410,
            rawBody = """{"code":"PICKUP_CHALLENGE_REVOKED","message":"Revoked","retryDirective":"REFRESH_RESOURCE"}"""
        )

        assertEquals(PickupVerificationError.Expired, expired.reason)
        assertEquals(PickupVerificationError.Revoked, revoked.reason)
    }

    @Test
    fun `409 stale assignment maps to typed conflict`() {
        val failure = PickupVerificationMapper.toFailure(
            statusCode = 409,
            rawBody = """{"code":"STALE_ASSIGNMENT","message":"Assignment changed","retryDirective":"REFRESH_RESOURCE","resourceId":"trip-1"}"""
        )

        assertEquals(PickupVerificationError.StaleAssignment("trip-1"), failure.reason)
        assertTrue(failure.error is AppError.Conflict)
    }

    @Test
    fun `404 not found and 503 unavailable do not become invalid-pin errors`() {
        val notFound = PickupVerificationMapper.toFailure(
            statusCode = 404,
            rawBody = """{"code":"PICKUP_CHALLENGE_NOT_FOUND","message":"Missing","retryDirective":"DO_NOT_RETRY"}"""
        )
        val unavailable = PickupVerificationMapper.toFailure(
            statusCode = 503,
            rawBody = """{"code":"DEPENDENCY_UNAVAILABLE","message":"Try again","retryDirective":"RETRY_SAME_COMMAND"}"""
        )

        assertEquals(PickupVerificationError.NotFound, notFound.reason)
        assertTrue(unavailable.reason is PickupVerificationError.Unavailable)
    }

    @Test
    fun `bare 400 without an envelope is the only status-based invalid-pin fallback`() {
        val failure = PickupVerificationMapper.toFailure(statusCode = 400, rawBody = null)

        assertEquals(PickupVerificationError.InvalidPin(null), failure.reason)
    }
}
