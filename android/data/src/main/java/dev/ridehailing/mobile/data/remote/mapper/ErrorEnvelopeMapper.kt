package dev.ridehailing.mobile.data.remote.mapper

import dev.ridehailing.mobile.data.remote.dto.ErrorEnvelopeDto
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.RetryDirective
import kotlinx.serialization.json.Json
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * Maps remote error envelopes and transport exceptions to typed domain [AppError]s (D-W03-02).
 *
 * Rules:
 * - Never parses exception message strings for control flow (docs/05D §3.5).
 * - Distinguishes between safe READ operations and MUTATING commands (docs/01 §1.3, docs/02 §ARCH-RH-018):
 *   - Timeout on safe READ -> [AppError.Transient] with [RetryDirective.RETRY_SAME_COMMAND].
 *   - Timeout on MUTATING command -> [AppError.UnknownOutcome] with [RetryDirective.RECONCILE_EXISTING] because
 *     remote state may have mutated.
 */
object ErrorEnvelopeMapper {

    private val json = Json { ignoreUnknownKeys = true }

    fun toDomain(dto: ErrorEnvelopeDto): AppError {
        val directive = parseRetryDirective(dto.retryDirective)
        return when (dto.code) {
            "VALIDATION_FAILED" -> AppError.Validation(
                message = dto.message,
                retryDirective = directive
            )
            "UNAUTHENTICATED" -> AppError.Auth(
                message = dto.message,
                retryDirective = directive
            )
            "FORBIDDEN" -> AppError.Permission(
                message = dto.message,
                retryDirective = directive
            )
            "IDEMPOTENCY_CONFLICT", "ACTIVE_TRIP_CONFLICT" -> AppError.Conflict(
                message = dto.message,
                resourceId = dto.resourceId,
                retryDirective = directive
            )
            "RATING_CONFLICT", "RATING_NOT_ALLOWED", "RECEIPT_NOT_AVAILABLE" -> AppError.Conflict(
                message = dto.message,
                resourceId = dto.resourceId,
                retryDirective = directive
            )
            "ACTIVE_TRIP_NOT_FOUND" -> AppError.Terminal(
                message = dto.message,
                retryDirective = directive
            )
            "INFRASTRUCTURE_ERROR" -> AppError.Transient(
                message = dto.message,
                retryDirective = directive
            )
            else -> when (directive) {
                RetryDirective.DO_NOT_RETRY -> AppError.Validation(dto.message, directive)
                RetryDirective.REAUTH_OR_USER_ACTION -> AppError.Auth(dto.message, directive)
                RetryDirective.REFRESH_RESOURCE -> AppError.Conflict(dto.message, dto.resourceId, directive)
                RetryDirective.RECONCILE_EXISTING -> AppError.UnknownOutcome(dto.message, dto.resourceId, directive)
                RetryDirective.SHOW_TERMINAL_RESULT -> AppError.Terminal(dto.message, directive)
                RetryDirective.RETRY_SAME_COMMAND -> AppError.Transient(dto.message, directive)
            }
        }
    }

    /**
     * Returns the stable wire code from a parseable error envelope, or null.
     * Callers keep the typed [AppError] for control flow and use this only to
     * surface quote-specific codes such as `PROMO_INVALID`.
     */
    fun wireCode(rawBody: String?): String? {
        if (rawBody.isNullOrBlank()) return null
        return try {
            json.decodeFromString<ErrorEnvelopeDto>(rawBody).code
        } catch (_: Exception) {
            null
        }
    }

    fun parseRetryDirective(wireDirective: String): RetryDirective {
        return when (wireDirective) {
            "DO_NOT_RETRY" -> RetryDirective.DO_NOT_RETRY
            "RETRY_SAME_COMMAND" -> RetryDirective.RETRY_SAME_COMMAND
            "RECONCILE_EXISTING" -> RetryDirective.RECONCILE_EXISTING
            "REFRESH_RESOURCE" -> RetryDirective.REFRESH_RESOURCE
            "REAUTH_OR_USER_ACTION" -> RetryDirective.REAUTH_OR_USER_ACTION
            "SHOW_TERMINAL_RESULT" -> RetryDirective.SHOW_TERMINAL_RESULT
            else -> RetryDirective.DO_NOT_RETRY
        }
    }

    /**
     * Operation-aware classification of transport/network exceptions.
     */
    fun mapNetworkException(throwable: Throwable, isMutating: Boolean = false): AppError {
        return when (throwable) {
            is SocketTimeoutException -> {
                if (isMutating) {
                    AppError.UnknownOutcome(
                        message = "Command timed out while executing. Outcome is unknown; must reconcile existing state.",
                        retryDirective = RetryDirective.RECONCILE_EXISTING
                    )
                } else {
                    AppError.Transient(
                        message = "Request timed out.",
                        retryDirective = RetryDirective.RETRY_SAME_COMMAND
                    )
                }
            }
            is UnknownHostException, is ConnectException -> {
                AppError.NetworkUnavailable(
                    message = "Network connection is unavailable.",
                    retryDirective = RetryDirective.RETRY_SAME_COMMAND
                )
            }
            is IOException -> {
                if (isMutating) {
                    AppError.UnknownOutcome(
                        message = "Network connection interrupted during command execution. Outcome is unknown.",
                        retryDirective = RetryDirective.RECONCILE_EXISTING
                    )
                } else {
                    AppError.NetworkUnavailable(
                        message = "Network communication error.",
                        retryDirective = RetryDirective.RETRY_SAME_COMMAND
                    )
                }
            }
            else -> AppError.Transient(
                message = "An unexpected error occurred.",
                retryDirective = RetryDirective.DO_NOT_RETRY
            )
        }
    }

    /**
     * Parses an HTTP error response body or falls back to standard HTTP status mapping.
     */
    fun mapHttpError(statusCode: Int, rawBody: String?, isMutating: Boolean = false): AppError {
        if (!rawBody.isNullOrBlank()) {
            try {
                val dto = json.decodeFromString<ErrorEnvelopeDto>(rawBody)
                return toDomain(dto)
            } catch (_: Exception) {
                // Ignore parse failures and fall back to status code mapping
            }
        }

        return when (statusCode) {
            400 -> AppError.Validation(
                message = "Invalid request.",
                retryDirective = RetryDirective.DO_NOT_RETRY
            )
            401 -> AppError.Auth(
                message = "Authentication required.",
                retryDirective = RetryDirective.REAUTH_OR_USER_ACTION
            )
            403 -> AppError.Permission(
                message = "Action not permitted.",
                retryDirective = RetryDirective.REAUTH_OR_USER_ACTION
            )
            404 -> AppError.Terminal(
                message = "Resource not found.",
                retryDirective = RetryDirective.DO_NOT_RETRY
            )
            409 -> AppError.Conflict(
                message = "Resource conflict detected.",
                retryDirective = RetryDirective.REFRESH_RESOURCE
            )
            in 500..599 -> {
                if (isMutating) {
                    AppError.UnknownOutcome(
                        message = "Server error ($statusCode) during mutation. Outcome is unknown.",
                        retryDirective = RetryDirective.RECONCILE_EXISTING
                    )
                } else {
                    AppError.Transient(
                        message = "Server temporarily unavailable ($statusCode).",
                        retryDirective = RetryDirective.RETRY_SAME_COMMAND
                    )
                }
            }
            else -> AppError.Transient(
                message = "Unexpected HTTP response ($statusCode).",
                retryDirective = RetryDirective.DO_NOT_RETRY
            )
        }
    }
}
