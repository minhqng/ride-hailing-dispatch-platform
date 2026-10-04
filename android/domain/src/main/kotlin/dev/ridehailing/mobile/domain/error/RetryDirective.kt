package dev.ridehailing.mobile.domain.error

/**
 * Canonical retry directives defined by docs/01 §8.2 and docs/05D §3.5.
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
