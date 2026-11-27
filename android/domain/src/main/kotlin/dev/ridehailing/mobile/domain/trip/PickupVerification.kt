package dev.ridehailing.mobile.domain.trip

import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.RetryDirective

/**
 * Typed Pickup PIN verification outcomes for
 * `POST /driver/rides/{tripId}/pickup/verify` (W12).
 *
 * The server owns the PIN, attempt window and lockout. Callers branch on
 * [PickupVerificationError] rather than HTTP status text or message strings.
 */
sealed interface PickupVerificationError {
    /** Wrong PIN; [remainingAttempts] is server-reported when present. */
    data class InvalidPin(val remainingAttempts: Int? = null) : PickupVerificationError

    /** Attempt window locked; [retryAfterSeconds] is server-reported when present. */
    data class Locked(val retryAfterSeconds: Int? = null) : PickupVerificationError

    /** Challenge lifetime elapsed; the caller should refresh the Trip/challenge. */
    data object Expired : PickupVerificationError

    /** Challenge was revoked or superseded. */
    data object Revoked : PickupVerificationError

    /** Assignment/reservation changed; reconcile canonical Trip state. */
    data class StaleAssignment(val resourceId: String? = null) : PickupVerificationError

    /** No current challenge exists for this Trip. */
    data object NotFound : PickupVerificationError

    /** Transport/dependency failure; the same verify command may be retried. */
    data class Unavailable(
        val message: String = "Pickup verification is unavailable."
    ) : PickupVerificationError
}

/**
 * Carries a typed [reason] through Kotlin [Result] alongside the canonical
 * [AppError] taxonomy. It deliberately does not extend the final
 * `AppErrorException`; callers that need the generic taxonomy read [error].
 */
class PickupVerificationException(
    val reason: PickupVerificationError,
    val error: AppError,
    val wireCode: String? = null,
    cause: Throwable? = null
) : Exception(error.message, cause)

/** Successful `verified=true` acknowledgement from the verify endpoint. */
data class PickupVerificationReceipt(
    val verified: Boolean,
    val challengeId: String?,
    val state: String?
)

fun PickupVerificationError.toAppError(resourceId: String? = null): AppError =
    when (this) {
        is PickupVerificationError.InvalidPin -> AppError.Validation(
            message = "The pickup PIN is incorrect.",
            retryDirective = RetryDirective.RETRY_SAME_COMMAND
        )
        is PickupVerificationError.Locked -> AppError.Transient(
            message = "Too many incorrect attempts; wait before retrying.",
            retryDirective = RetryDirective.REFRESH_RESOURCE
        )
        PickupVerificationError.Expired -> AppError.Conflict(
            message = "The pickup challenge expired; refresh the ride.",
            resourceId = resourceId,
            retryDirective = RetryDirective.REFRESH_RESOURCE
        )
        PickupVerificationError.Revoked -> AppError.Conflict(
            message = "The pickup challenge was revoked by a newer assignment.",
            resourceId = resourceId,
            retryDirective = RetryDirective.REFRESH_RESOURCE
        )
        is PickupVerificationError.StaleAssignment -> AppError.Conflict(
            message = "The ride assignment changed; refresh the current ride.",
            resourceId = resourceId,
            retryDirective = RetryDirective.REFRESH_RESOURCE
        )
        PickupVerificationError.NotFound -> AppError.Terminal(
            message = "No current pickup challenge exists for this ride.",
            retryDirective = RetryDirective.DO_NOT_RETRY
        )
        is PickupVerificationError.Unavailable -> AppError.Transient(
            message = message,
            retryDirective = RetryDirective.RETRY_SAME_COMMAND
        )
    }
