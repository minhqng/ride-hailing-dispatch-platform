package dev.ridehailing.mobile.domain.trip

import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.RetryDirective

/**
 * Server status of the internal mock PSP (sandbox) checkout session.
 *
 * `NONE` is the canonical answer when no session exists for a Trip; it is a
 * real server answer, never a fallback the client invents. `UNKNOWN` keeps a
 * future status honest: callers must not treat it as paid or as terminal.
 */
enum class SandboxPaymentStatus {
    NONE,
    PENDING,
    PAID,
    CANCELLED,
    EXPIRED,
    UNKNOWN
}

/**
 * One sandbox payment session as reported by
 * `POST|GET /rides/{tripId}/sandbox-payment` (Rider auth).
 *
 * Every optional field stays null when the server omitted it. In particular a
 * NONE answer carries no session id, amount, expiry or checkout URL.
 */
data class SandboxPayment(
    val sessionId: String? = null,
    val status: SandboxPaymentStatus,
    val amountMinor: Long? = null,
    val currency: String? = null,
    val expiresAt: String? = null,
    val checkoutUrl: String? = null,
    val paidAt: String? = null
)

/**
 * Typed sandbox-payment outcomes the UI must distinguish.
 *
 * `Disabled` is the deployment flag being off, `NotApplicable` means this Trip
 * cannot use the sandbox PSP at all, and `TripNotFound` means the Rider has no
 * ACTIVE trip for that id. All three must be shown as factual copy, never as a
 * generic network error.
 */
sealed interface SandboxPaymentError {
    /** `409 SANDBOX_DISABLED` — the sandbox PSP is off in this deployment. */
    data object Disabled : SandboxPaymentError

    /** `409 PAYMENT_NOT_APPLICABLE` — this Trip's payment path cannot use the sandbox. */
    data object NotApplicable : SandboxPaymentError

    /** `404 ACTIVE_TRIP_NOT_FOUND` — no active Trip for this Rider. */
    data object TripNotFound : SandboxPaymentError

    /** Transport or unexpected dependency failure; [message] is never parsed for control flow. */
    data class Unavailable(
        val message: String = "Sandbox payment is unavailable."
    ) : SandboxPaymentError
}

/**
 * Carries a typed [reason] through Kotlin [Result] alongside the canonical
 * [AppError] taxonomy (same convention as [PickupVerificationException]).
 */
class SandboxPaymentException(
    val reason: SandboxPaymentError,
    val error: AppError,
    val wireCode: String? = null,
    cause: Throwable? = null
) : Exception(error.message, cause)

fun SandboxPaymentError.toAppError(resourceId: String? = null): AppError = when (this) {
    SandboxPaymentError.Disabled -> AppError.Validation(
        message = "Online sandbox payment is disabled in this deployment.",
        retryDirective = RetryDirective.DO_NOT_RETRY
    )
    SandboxPaymentError.NotApplicable -> AppError.Conflict(
        message = "This trip cannot be paid through the sandbox checkout.",
        resourceId = resourceId,
        retryDirective = RetryDirective.DO_NOT_RETRY
    )
    SandboxPaymentError.TripNotFound -> AppError.Terminal(
        message = "No active trip found for this rider.",
        retryDirective = RetryDirective.DO_NOT_RETRY
    )
    is SandboxPaymentError.Unavailable -> AppError.Transient(
        message = message,
        retryDirective = RetryDirective.RETRY_SAME_COMMAND
    )
}
