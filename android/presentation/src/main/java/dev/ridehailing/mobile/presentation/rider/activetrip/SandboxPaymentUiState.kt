package dev.ridehailing.mobile.presentation.rider.activetrip

/**
 * Client-observation state for the internal mock PSP (sandbox) checkout.
 *
 * Only [Paid] claims money moved, and it is entered solely from a server
 * `PAID` answer. [Idle] is the honest "not attempted" state; a missing
 * session, status or checkout URL never becomes any other state.
 */
sealed interface SandboxPaymentUiState {
    /** No sandbox payment attempted for this screen. */
    data object Idle : SandboxPaymentUiState

    /** The start POST is in flight (button shows its loading copy). */
    data object Starting : SandboxPaymentUiState

    /** A PENDING session exists; the screen polls every 2s while resumed. */
    data class AwaitingPayment(val startedAtMillis: Long) : SandboxPaymentUiState

    /** Server confirmed the sandbox session was paid. */
    data object Paid : SandboxPaymentUiState

    /** Server reported the session was cancelled by the rider. */
    data object Cancelled : SandboxPaymentUiState

    /** Server reported the session expired before payment. */
    data object Expired : SandboxPaymentUiState

    /** The local 5-minute polling window elapsed without a final status. */
    data object TimedOut : SandboxPaymentUiState

    /** Start/poll failed with a typed cause; [message] is Vietnamese UI copy. */
    data class Failed(val message: String) : SandboxPaymentUiState
}
