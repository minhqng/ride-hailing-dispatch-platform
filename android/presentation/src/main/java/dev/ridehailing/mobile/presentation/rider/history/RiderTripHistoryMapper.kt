package dev.ridehailing.mobile.presentation.rider.history

import dev.ridehailing.mobile.domain.trip.TripSnapshot

/**
 * Pure `TripSnapshot → TripHistoryItem` mapping for the activity shell
 * (D-W09-06, D-W09-07).
 *
 * Rules:
 * - Canonical fields pass through verbatim; fare is never recalculated.
 * - Terminal classification covers exactly the canonical terminal states;
 *   any unknown server state is treated as non-terminal (fail closed), so
 *   its receipt presentation stays Pending and never implies completion.
 * - The canonical Trip-side authorization flag passes through as a neutral
 *   fact; it is never upgraded to a capture result.
 * - No payment success, receipt number or capture outcome is ever derived:
 *   the payment/receipt contract is unavailable, so terminal rides map to
 *   [ReceiptPresentation.ReceiptUnavailable] and everything else to
 *   [ReceiptPresentation.Pending].
 */
object RiderTripHistoryMapper {

    private val terminalStates = setOf("COMPLETED", "CANCELLED", "MATCH_FAILED")

    fun map(snapshot: TripSnapshot): TripHistoryItem {
        val terminal = snapshot.state in terminalStates
        return TripHistoryItem(
            tripId = snapshot.tripId,
            state = snapshot.state,
            stateIsTerminal = terminal,
            fareAmountMinor = snapshot.fareAmountMinor,
            fareCurrency = snapshot.fareCurrency,
            createdAt = snapshot.createdAt,
            lastUpdatedAt = snapshot.lastUpdatedAt,
            isPaymentAuthorized = snapshot.isPaymentAuthorized,
            receiptState = if (terminal) {
                ReceiptPresentation.ReceiptUnavailable
            } else {
                ReceiptPresentation.Pending
            }
        )
    }
}
