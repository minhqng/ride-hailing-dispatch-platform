package dev.ridehailing.mobile.data.remote.mapper

import dev.ridehailing.mobile.data.remote.dto.ErrorEnvelopeDto
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.RetryDirective
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class ErrorEnvelopeMapperTest {

    @Test
    fun `maps VALIDATION_FAILED wire code to AppError Validation with DO_NOT_RETRY`() {
        val dto = ErrorEnvelopeDto(
            code = "VALIDATION_FAILED",
            message = "Pickup location is required",
            retryDirective = "DO_NOT_RETRY"
        )
        val error = ErrorEnvelopeMapper.toDomain(dto)
        assertTrue(error is AppError.Validation)
        assertEquals("Pickup location is required", error.message)
        assertEquals(RetryDirective.DO_NOT_RETRY, error.retryDirective)
    }

    @Test
    fun `maps UNAUTHENTICATED wire code to AppError Auth with REAUTH_OR_USER_ACTION`() {
        val dto = ErrorEnvelopeDto(
            code = "UNAUTHENTICATED",
            message = "Invalid or expired session token",
            retryDirective = "REAUTH_OR_USER_ACTION"
        )
        val error = ErrorEnvelopeMapper.toDomain(dto)
        assertTrue(error is AppError.Auth)
        assertEquals(RetryDirective.REAUTH_OR_USER_ACTION, error.retryDirective)
    }

    @Test
    fun `maps FORBIDDEN wire code to AppError Permission with REAUTH_OR_USER_ACTION`() {
        val dto = ErrorEnvelopeDto(
            code = "FORBIDDEN",
            message = "Driver role required for this endpoint",
            retryDirective = "REAUTH_OR_USER_ACTION"
        )
        val error = ErrorEnvelopeMapper.toDomain(dto)
        assertTrue(error is AppError.Permission)
        assertEquals(RetryDirective.REAUTH_OR_USER_ACTION, error.retryDirective)
    }

    @Test
    fun `maps ACTIVE_TRIP_CONFLICT wire code to AppError Conflict with resourceId and REFRESH_RESOURCE`() {
        val dto = ErrorEnvelopeDto(
            code = "ACTIVE_TRIP_CONFLICT",
            message = "Rider already has an active trip",
            retryDirective = "REFRESH_RESOURCE",
            resourceId = "trip-active-999"
        )
        val error = ErrorEnvelopeMapper.toDomain(dto)
        assertTrue(error is AppError.Conflict)
        val conflict = error as AppError.Conflict
        assertEquals("trip-active-999", conflict.resourceId)
        assertEquals(RetryDirective.REFRESH_RESOURCE, conflict.retryDirective)
    }

    @Test
    fun `maps safe GET timeout to AppError Transient with RETRY_SAME_COMMAND`() {
        val exception = SocketTimeoutException("Read timed out")
        val error = ErrorEnvelopeMapper.mapNetworkException(exception, isMutating = false)

        assertTrue(error is AppError.Transient)
        assertEquals(RetryDirective.RETRY_SAME_COMMAND, error.retryDirective)
    }

    @Test
    fun `maps mutating POST timeout to AppError UnknownOutcome with RECONCILE_EXISTING`() {
        // Crucial invariant: never blindly retry mutating requests on timeout
        val exception = SocketTimeoutException("Write timed out")
        val error = ErrorEnvelopeMapper.mapNetworkException(exception, isMutating = true)

        assertTrue(error is AppError.UnknownOutcome)
        assertEquals(RetryDirective.RECONCILE_EXISTING, error.retryDirective)
    }

    @Test
    fun `maps UnknownHostException to AppError NetworkUnavailable`() {
        val exception = UnknownHostException("gateway.ridehailing.internal")
        val error = ErrorEnvelopeMapper.mapNetworkException(exception, isMutating = false)

        assertTrue(error is AppError.NetworkUnavailable)
        assertEquals(RetryDirective.RETRY_SAME_COMMAND, error.retryDirective)
    }

    @Test
    fun `maps ConnectException to AppError NetworkUnavailable`() {
        val exception = ConnectException("Failed to connect to 10.0.2.2:8080")
        val error = ErrorEnvelopeMapper.mapNetworkException(exception, isMutating = false)

        assertTrue(error is AppError.NetworkUnavailable)
        assertEquals(RetryDirective.RETRY_SAME_COMMAND, error.retryDirective)
    }

    @Test
    fun `mapHttpError parses valid ErrorEnvelope json payload`() {
        val jsonPayload = """
            {
                "code": "ACTIVE_TRIP_NOT_FOUND",
                "message": "No active trip found for rider",
                "retryDirective": "SHOW_TERMINAL_RESULT",
                "retryAfterMs": null
            }
        """.trimIndent()

        val error = ErrorEnvelopeMapper.mapHttpError(404, jsonPayload)
        assertTrue(error is AppError.Terminal)
        assertEquals("No active trip found for rider", error.message)
        assertEquals(RetryDirective.SHOW_TERMINAL_RESULT, error.retryDirective)
    }

    @Test
    fun `mapHttpError falls back gracefully on malformed json payload`() {
        val malformedPayload = "<html><body>502 Bad Gateway</body></html>"
        val error = ErrorEnvelopeMapper.mapHttpError(502, malformedPayload, isMutating = false)

        assertTrue(error is AppError.Transient)
        assertEquals(RetryDirective.RETRY_SAME_COMMAND, error.retryDirective)
    }

    @Test
    fun `mapHttpError falls back to UnknownOutcome for 500 on mutating operation`() {
        val error = ErrorEnvelopeMapper.mapHttpError(500, null, isMutating = true)

        assertTrue(error is AppError.UnknownOutcome)
        assertEquals(RetryDirective.RECONCILE_EXISTING, error.retryDirective)
    }
}
