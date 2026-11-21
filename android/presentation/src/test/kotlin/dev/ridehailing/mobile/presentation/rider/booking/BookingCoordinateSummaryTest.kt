package dev.ridehailing.mobile.presentation.rider.booking

import dev.ridehailing.mobile.domain.map.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BookingCoordinateSummaryTest {
    @Test
    fun manualSummaryRejectsWorldCopyLongitudeInsteadOfDisplayingAnotherPlace() {
        for (longitude in listOf("181", "-181", "540", "NaN", "Infinity")) {
            assertNull("Invalid manual longitude must not appear selected", parsePointOrNull("0", longitude))
        }
    }

    @Test
    fun manualSummaryPreservesCanonicalBoundaryAndRejectsInvalidLatitude() {
        assertEquals(GeoPoint(90.0, 180.0), parsePointOrNull("90", "180"))
        assertEquals(GeoPoint(-90.0, -180.0), parsePointOrNull("-90", "-180"))
        assertNull(parsePointOrNull("91", "0"))
        assertNull(parsePointOrNull("", "0"))
        assertNull(parsePointOrNull("NaN", "0"))
    }
}
