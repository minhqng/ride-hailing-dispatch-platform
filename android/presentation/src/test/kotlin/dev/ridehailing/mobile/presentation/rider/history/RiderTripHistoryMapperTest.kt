package dev.ridehailing.mobile.presentation.rider.history

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Mapper proofs for the read-only activity shell (D-W09-06, D-W09-07):
 * canonical fields pass through verbatim; terminal classification is exact;
 * receipt presentation never claims payment success.
 */
class RiderTripHistoryMapperTest {

    private fun snapshot(state: String) = TripSnapshot(
        tripId = "trip-1",
        state = state,
        statusVersion = 4L,
        pickup = GeoPoint(10.772, 106.698),
        dropoff = GeoPoint(10.818, 106.652),
        fareAmountMinor = 185000L,
        fareCurrency = "VND",
        matchingRound = 1,
        createdAt = "2026-10-25T09:00:00Z",
        lastUpdatedAt = "2026-10-25T09:05:00Z",
        isPaymentAuthorized = true
    )

    @Test
    fun `canonical fields pass through verbatim`() {
        val item = RiderTripHistoryMapper.map(snapshot("IN_PROGRESS"))

        assertEquals("trip-1", item.tripId)
        assertEquals("IN_PROGRESS", item.state)
        assertEquals(185000L, item.fareAmountMinor)
        assertEquals("VND", item.fareCurrency)
        assertEquals("2026-10-25T09:00:00Z", item.createdAt)
        assertEquals("2026-10-25T09:05:00Z", item.lastUpdatedAt)
    }

    @Test
    fun `canonical route coordinates pass through for the card summary`() {
        val item = RiderTripHistoryMapper.map(snapshot("COMPLETED"))

        assertEquals(10.772, item.pickup?.latitude ?: 0.0, 0.0)
        assertEquals(106.698, item.pickup?.longitude ?: 0.0, 0.0)
        assertEquals(10.818, item.dropoff?.latitude ?: 0.0, 0.0)
        assertEquals(106.652, item.dropoff?.longitude ?: 0.0, 0.0)
    }

    @Test
    fun `non-terminal states present a pending receipt`() {
        listOf("MATCHING", "DRIVER_RESERVED", "DRIVER_ACCEPTED", "READY_TO_START", "IN_PROGRESS", "RECOVERING")
            .forEach { state ->
                val item = RiderTripHistoryMapper.map(snapshot(state))
                assertEquals(false, item.stateIsTerminal)
                assertEquals(ReceiptPresentation.Pending, item.receiptState)
            }
    }

    @Test
    fun `terminal states present a receipt on demand instead of claiming unavailable`() {
        listOf("COMPLETED", "CANCELLED", "MATCH_FAILED").forEach { state ->
            val item = RiderTripHistoryMapper.map(snapshot(state))
            assertEquals(true, item.stateIsTerminal)
            // Terminal rides DO have a receipt; it is fetched on demand, so the
            // list must not pre-claim unavailability.
            assertEquals(ReceiptPresentation.OnDemand, item.receiptState)
        }
    }

    @Test
    fun `canonical payment authorization passes through without becoming a receipt`() {
        val authorized = RiderTripHistoryMapper.map(snapshot("COMPLETED"))
        assertEquals(true, authorized.isPaymentAuthorized)
        assertEquals(ReceiptPresentation.OnDemand, authorized.receiptState)

        val unauthorized = RiderTripHistoryMapper.map(
            snapshot("COMPLETED").copy(isPaymentAuthorized = false)
        )
        assertEquals(false, unauthorized.isPaymentAuthorized)
        assertEquals(ReceiptPresentation.OnDemand, unauthorized.receiptState)
    }

    @Test
    fun `unknown server state fails closed to non-terminal pending`() {
        val item = RiderTripHistoryMapper.map(snapshot("SOME_FUTURE_STATE"))

        assertEquals(false, item.stateIsTerminal)
        assertEquals(ReceiptPresentation.Pending, item.receiptState)
    }
}
