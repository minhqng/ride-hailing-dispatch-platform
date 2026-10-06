package dev.ridehailing.mobile.domain.driver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DriverStateTest {

    @Test
    fun `driverStatus contains only canonical business domain states`() {
        val states = DriverStatus.values()
        assertEquals(4, states.size)
        assertTrue(states.contains(DriverStatus.OFFLINE))
        assertTrue(states.contains(DriverStatus.AVAILABLE))
        assertTrue(states.contains(DriverStatus.RESERVED))
        assertTrue(states.contains(DriverStatus.ON_TRIP))
    }

    @Test
    fun `valid driverState instantiates with defaults`() {
        val state = DriverState(
            driverId = "drv-101",
            status = DriverStatus.OFFLINE,
            version = 0
        )
        assertEquals("drv-101", state.driverId)
        assertEquals(DriverStatus.OFFLINE, state.status)
        assertEquals(0, state.version)
        assertNull(state.currentTripId)
        assertNull(state.currentReservationId)
    }

    @Test
    fun `driverState retains trip and reservation references when provided`() {
        val state = DriverState(
            driverId = "drv-102",
            status = DriverStatus.RESERVED,
            version = 3,
            currentTripId = "trip-900",
            currentReservationId = "res-400"
        )
        assertEquals("trip-900", state.currentTripId)
        assertEquals("res-400", state.currentReservationId)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `blank driverId throws IllegalArgumentException`() {
        DriverState(
            driverId = "   ",
            status = DriverStatus.OFFLINE,
            version = 1
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `negative version throws IllegalArgumentException`() {
        DriverState(
            driverId = "drv-103",
            status = DriverStatus.OFFLINE,
            version = -1
        )
    }
}
