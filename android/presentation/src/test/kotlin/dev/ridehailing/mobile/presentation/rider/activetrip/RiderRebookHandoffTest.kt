package dev.ridehailing.mobile.presentation.rider.activetrip

import dev.ridehailing.mobile.domain.map.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * "Đặt lại" hands the failed Trip's journey to the booking form exactly once.
 * A stale draft must never leak into a later, unrelated booking.
 */
class RiderRebookHandoffTest {

    private fun draft() = RiderRebookDraft(
        pickup = GeoPoint(10.772, 106.698),
        dropoff = GeoPoint(10.818, 106.652),
        stops = listOf(GeoPoint(10.79, 106.68)),
        pickupLabel = "12 Nguyễn Huệ",
        dropoffLabel = "Chợ Bến Thành",
        stopLabels = listOf("Dinh Độc Lập"),
    )

    @Before
    fun clearHandoff() {
        RiderRebookHandoff.offer(null)
    }

    @Test
    fun `offered draft is consumed once and preserves every point`() {
        val offered = draft()
        RiderRebookHandoff.offer(offered)

        val consumed = RiderRebookHandoff.consume()
        assertEquals(offered, consumed)
        assertEquals(offered.dropoff, consumed!!.dropoff)
        assertEquals(offered.stops, consumed.stops)
        assertEquals("Chợ Bến Thành", consumed.dropoffLabel)
        assertNull("a second consume must not replay the same journey", RiderRebookHandoff.consume())
    }

    @Test
    fun `clearing an old draft leaves the next form empty`() {
        RiderRebookHandoff.offer(draft())
        RiderRebookHandoff.offer(null)
        assertNull(RiderRebookHandoff.peek())
        assertNull(RiderRebookHandoff.consume())
    }
}
