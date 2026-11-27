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
    cause: Throwable? = null,
    /**
     * Stable wire envelope code (for example `PROMO_INVALID` or
     * `ROUTE_UNAVAILABLE`) when the failure came from an HTTP error body.
     * Presentation may show it next to the typed category, but must never
     * parse [Exception.message] to recover it.
     */
    val wireCode: String? = null
) : Exception(error.message, cause)
