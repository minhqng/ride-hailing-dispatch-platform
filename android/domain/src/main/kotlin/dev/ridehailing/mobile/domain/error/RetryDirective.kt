package dev.ridehailing.mobile.domain.error

/**
 * Canonical retry directives used by the data and presentation layers.
 * Guides client recovery behavior without inventing arbitrary retry semantics.
 */
enum class RetryDirective {
    DO_NOT_RETRY,
    RETRY_SAME_COMMAND,
    RECONCILE_EXISTING,
    REFRESH_RESOURCE,
    REAUTH_OR_USER_ACTION,
    SHOW_TERMINAL_RESULT
}
