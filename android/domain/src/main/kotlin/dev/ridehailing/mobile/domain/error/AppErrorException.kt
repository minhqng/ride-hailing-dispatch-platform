package dev.ridehailing.mobile.domain.error

/**
 * Typed carrier preserving a canonical [AppError] through Kotlin [Result] boundaries (A-W04-M01).
 *
 * Repository ports return `Result<T>`; without a carrier the typed error taxonomy would be
 * erased into an untyped message string, forcing callers to parse text for control flow
 * (forbidden by docs/05D §3.5). Failures produced by data-layer mappers always carry this
 * exception, so use cases and ViewModels branch on [error] (code/retryDirective/resourceId),
 * never on message text.
 */
class AppErrorException(
    val error: AppError,
    cause: Throwable? = null
) : Exception(error.message, cause)
