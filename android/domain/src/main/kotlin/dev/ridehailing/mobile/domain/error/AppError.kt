package dev.ridehailing.mobile.domain.error

/**
 * A backend capability that a given deployment may intentionally not map.
 *
 * The server gates some routes behind an operator flag, so an unmapped route is
 * an *absent feature*, not a missing resource. Naming the capability keeps that
 * answer typed instead of inferring it from a status code or a message string.
 */
enum class AppCapability {
    /** `POST /rides/{tripId}/unable-to-pickup` (Driver ride rescue). */
    RIDE_RESCUE
}

/**
 * Canonical application and domain error taxonomy defined by docs/05D §3.5.
 * Presentation layers branch on these typed categories rather than parsing exception strings.
 */
sealed interface AppError {
    val message: String
    val retryDirective: RetryDirective

    data class Validation(
        override val message: String,
        override val retryDirective: RetryDirective = RetryDirective.DO_NOT_RETRY
    ) : AppError

    data class Auth(
        override val message: String,
        override val retryDirective: RetryDirective = RetryDirective.REAUTH_OR_USER_ACTION
    ) : AppError

    data class Permission(
        override val message: String,
        override val retryDirective: RetryDirective = RetryDirective.REAUTH_OR_USER_ACTION
    ) : AppError

    data class Conflict(
        override val message: String,
        val resourceId: String? = null,
        override val retryDirective: RetryDirective = RetryDirective.REFRESH_RESOURCE
    ) : AppError

    data class Transient(
        override val message: String,
        override val retryDirective: RetryDirective = RetryDirective.RETRY_SAME_COMMAND
    ) : AppError

    data class UnknownOutcome(
        override val message: String,
        val resourceId: String? = null,
        override val retryDirective: RetryDirective = RetryDirective.RECONCILE_EXISTING
    ) : AppError

    data class NetworkUnavailable(
        override val message: String = "Network connection is unavailable.",
        override val retryDirective: RetryDirective = RetryDirective.RETRY_SAME_COMMAND
    ) : AppError

    data class Terminal(
        override val message: String,
        override val retryDirective: RetryDirective = RetryDirective.SHOW_TERMINAL_RESULT
    ) : AppError

    /**
     * The deployment does not offer [capability] at all.
     *
     * Distinct from [Terminal] on purpose: a terminal result means "this
     * resource's outcome is final, show it", while this means "the feature does
     * not exist in this build, so nothing was attempted and nothing is wrong
     * with the data". A caller must never render it as a generic not-found and
     * must never retry it — no retry can create a route the server never mapped
     * — but it also must not read as a bug: the honest answer is that the
     * capability is unavailable in this build.
     */
    data class CapabilityUnavailable(
        override val message: String,
        val capability: AppCapability,
        override val retryDirective: RetryDirective = RetryDirective.DO_NOT_RETRY
    ) : AppError
}
