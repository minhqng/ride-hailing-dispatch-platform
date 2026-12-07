package dev.ridehailing.mobile.presentation.rider.history

import dev.ridehailing.mobile.domain.trip.RideHistoryItem
import dev.ridehailing.mobile.domain.trip.TripSnapshot

/**
 * Pure mapping for the activity shell (D-W09-06, D-W09-07).
 *
 * The backend history item carries the same canonical facts as the per-Trip
 * snapshot; both map to the same screen item so v1 and backend modes never
 * diverge in presentation. Fares pass through verbatim and terminal states
 * still never claim a capture outcome.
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
            // Terminal means a receipt IS available on demand; it is not a
            // claim that the receipt is missing.
            receiptState = if (terminal) {
                ReceiptPresentation.OnDemand
            } else {
                ReceiptPresentation.Pending
            },
            serviceTier = snapshot.serviceTier,
            paymentMethod = snapshot.paymentMethod,
            arrivedAt = snapshot.arrivedAt,
            completedAt = snapshot.completedAt,
            pickup = snapshot.pickup,
            dropoff = snapshot.dropoff
        )
    }

    fun map(item: RideHistoryItem): TripHistoryItem {
        val terminal = item.state in terminalStates
        return TripHistoryItem(
            tripId = item.tripId,
            state = item.state,
            stateIsTerminal = terminal,
            fareAmountMinor = item.fareAmountMinor,
            fareCurrency = item.fareCurrency,
            createdAt = item.createdAt,
            lastUpdatedAt = item.lastUpdatedAt,
            isPaymentAuthorized = false,
            // Terminal means a receipt IS available on demand; it is not a
            // claim that the receipt is missing.
            receiptState = if (terminal) {
                ReceiptPresentation.OnDemand
            } else {
                ReceiptPresentation.Pending
            },
            serviceTier = item.serviceTier,
            paymentMethod = item.paymentMethod,
            arrivedAt = item.arrivedAt,
            completedAt = item.completedAt,
            pickup = item.pickup,
            dropoff = item.dropoff
        )
    }
}
