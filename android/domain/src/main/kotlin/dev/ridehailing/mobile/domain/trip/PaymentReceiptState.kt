package dev.ridehailing.mobile.domain.trip

/**
 * Domain representation of payment capture / receipt lifecycle (docs/01 §4.9, §6.12, §6.13, docs/05D §14.2 D-W10-08).
 *
 * Invariants:
 * - COMPLETED is terminal for the physical ride; later capture failure or delay
 *   MUST NOT roll back or mutate the COMPLETED trip state (RHI-023).
 * - Distinguishes between settled capture and pending/review states truthfully.
 * - Does NOT synthesize or invent fake operation keys without an authoritative Payment source.
 */
sealed interface PaymentReceiptState {
    val canonicalName: String
    val isSettled: Boolean get() = false
    data object AuthorizationPending : PaymentReceiptState {
        override val canonicalName: String = "PENDING"
    }

    data object Authorized : PaymentReceiptState {
        override val canonicalName: String = "AUTHORIZED"
    }

    data class Captured(
        val operationKey: String? = null,
        val capturedAt: String? = null
    ) : PaymentReceiptState {
        override val canonicalName: String = "CAPTURED"
        override val isSettled: Boolean get() = true
    }

    data object PendingCapture : PaymentReceiptState {
        override val canonicalName: String = "PENDING_CAPTURE"
    }

    /**
     * COMPLETED CASH Trip with no driver attestation yet.
     * Money has NOT been recorded as collected; the receipt must never claim
     * a capture for this state.
     */
    data object CashPendingCollection : PaymentReceiptState {
        override val canonicalName: String = "CASH_PENDING_COLLECTION"
    }

    /**
     * Trip paid through the internal mock PSP (sandbox). Takes precedence over
     * [CashCollected] when the server reports both, matching `ONLINE_PAID`
     * status precedence.
     */
    data class OnlinePaid(
        val paidAt: String? = null
    ) : PaymentReceiptState {
        override val canonicalName: String = "ONLINE_PAID"
        override val isSettled: Boolean get() = true
    }

    /**
     * Completed cash trip with a durable driver attestation.
     */
    data class CashCollected(
        val collectedAmountMinor: Long? = null,
        val confirmedAt: String? = null,
        val confirmedByDriverId: String? = null
    ) : PaymentReceiptState {
        override val canonicalName: String = "CASH_COLLECTED"
        override val isSettled: Boolean get() = true
    }

    data class PendingReview(
        val reason: String = "Payment capture pending settlement",
        val operationKey: String? = null
    ) : PaymentReceiptState {
        override val canonicalName: String = "PENDING_REVIEW"
    }

    data object Unavailable : PaymentReceiptState {
        override val canonicalName: String = "UNAVAILABLE"
    }

    data class Failed(
        val error: String,
        val operationKey: String? = null
    ) : PaymentReceiptState {
        override val canonicalName: String = "FAILED"
    }
}
