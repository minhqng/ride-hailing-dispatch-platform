package dev.ridehailing.mobile.domain.error

import org.junit.Assert.assertEquals
import org.junit.Test

class AppErrorTest {

    @Test
    fun `validation error defaults to DO_NOT_RETRY directive`() {
        val error = AppError.Validation(
            message = "Invalid payload"
        )
        assertEquals(RetryDirective.DO_NOT_RETRY, error.retryDirective)
        assertEquals("Invalid payload", error.message)
    }

    @Test
    fun `auth error defaults to REAUTH_OR_USER_ACTION directive`() {
        val error = AppError.Auth(
            message = "Unauthorized"
        )
        assertEquals(RetryDirective.REAUTH_OR_USER_ACTION, error.retryDirective)
    }

    @Test
    fun `conflict error defaults to REFRESH_RESOURCE directive`() {
        val error = AppError.Conflict(
            message = "Active trip already exists",
            resourceId = "trip-123"
        )
        assertEquals(RetryDirective.REFRESH_RESOURCE, error.retryDirective)
        assertEquals("trip-123", error.resourceId)
    }

    @Test
    fun `unknown outcome error defaults to RECONCILE_EXISTING on mutating command failure`() {
        val error = AppError.UnknownOutcome(
            message = "Mutating POST timed out; outcome unknown",
            resourceId = "client-cmd-456"
        )
        assertEquals(RetryDirective.RECONCILE_EXISTING, error.retryDirective)
        assertEquals("client-cmd-456", error.resourceId)
    }

    @Test
    fun `transient error defaults to RETRY_SAME_COMMAND directive`() {
        val error = AppError.Transient(
            message = "Safe read timeout"
        )
        assertEquals(RetryDirective.RETRY_SAME_COMMAND, error.retryDirective)
    }

    @Test
    fun `network unavailable error defaults to RETRY_SAME_COMMAND directive`() {
        val error = AppError.NetworkUnavailable()
        assertEquals(RetryDirective.RETRY_SAME_COMMAND, error.retryDirective)
        assertEquals("Network connection is unavailable.", error.message)
    }

    @Test
    fun `terminal error defaults to SHOW_TERMINAL_RESULT directive`() {
        val error = AppError.Terminal(
            message = "Account permanently suspended"
        )
        assertEquals(RetryDirective.SHOW_TERMINAL_RESULT, error.retryDirective)
    }
}
