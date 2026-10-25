package dev.ridehailing.mobile.domain.trip

/**
 * Domain representation of payment capture / receipt lifecycle (docs/01 §4.9, §6.12, §6.13, docs/05D §14.2 D-W10-08).
 *
 * Invariants:
 * - COMPLETED is terminal for the physical ride; later capture failure or delay
 *   MUST NOT roll back or mutate the COMPLETED trip state (RHI-023).
 * - Distinguishes between settled capture and pending/review states truthfully.
 */
sealed interface PaymentReceiptState {
    val canonicalName: String
    val isSettled: Boolean get() = false

    data object Authorized : PaymentReceiptState {
        override val canonicalName: String = "AUTHORIZED"
    }

    data class Captured(
        val operationKey: String,
        val capturedAt: String
    ) : PaymentReceiptState {
        override val canonicalName: String = "CAPTURED"
        override val isSettled: Boolean get() = true
    }

    data class PendingReview(
        val operationKey: String,
        val reason: String
    ) : PaymentReceiptState {
        override val canonicalName: String = "PENDING_REVIEW"
    }

    data class Failed(
        val operationKey: String,
        val error: String
    ) : PaymentReceiptState {
        override val canonicalName: String = "FAILED"
    }
}

