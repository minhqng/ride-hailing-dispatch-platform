package dev.ridehailing.mobile.domain.driver.offer

import org.junit.Assert.assertEquals
import org.junit.Test

class DriverOfferRefTest {

    @Test
    fun `constructor preserves valid tripId`() {
        val tripId = "trip-test-123"
        val ref = DriverOfferRef(tripId = tripId)
        assertEquals(tripId, ref.tripId)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `constructor rejects blank tripId`() {
        DriverOfferRef(tripId = "   ")
    }

    @Test(expected = IllegalArgumentException::class)
    fun `constructor rejects empty tripId`() {
        DriverOfferRef(tripId = "")
    }
}
