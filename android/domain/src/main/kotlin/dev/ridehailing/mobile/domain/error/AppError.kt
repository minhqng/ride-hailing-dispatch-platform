package dev.ridehailing.mobile.domain.error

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
}
