package dev.ridehailing.mobile.presentation.driver.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Presentation-only copy rules: diagnostic lifecycle/session failures never
 * reach the Driver as raw English, and identifiers stay short references.
 */
class DriverHomePresentationTest {

    @Test
    fun `raw lifecycle generation failure becomes neutral session copy`() {
        assertEquals(
            DriverSessionChangedMessage,
            driverHomeUserFacingError(
                "Driver lifecycle generation changed; stale callback must not acquire command identity."
            )
        )
        assertEquals(
            DriverSessionChangedMessage,
            driverHomeUserFacingError("No authenticated Driver lifecycle session is bound.")
        )
        assertEquals(
            DriverSessionChangedMessage,
            driverHomeUserFacingError("Driver session recovery required.")
        )
    }

    @Test
    fun `product facing messages pass through unchanged`() {
        assertEquals(
            "Recovery service unavailable.",
            driverHomeUserFacingError("Recovery service unavailable.")
        )
        assertNull(driverHomeUserFacingError(null))
        assertNull(driverHomeUserFacingError("   "))
    }

    @Test
    fun `trip reference is the first eight characters in upper case`() {
        assertEquals(
            "12345678",
            driverTripShortReference("12345678-1234-1234-1234-123456789abc")
        )
        assertEquals("TRIP-42", driverTripShortReference("  trip-42  "))
        assertNull(driverTripShortReference(null))
        assertNull(driverTripShortReference("   "))
    }
}
