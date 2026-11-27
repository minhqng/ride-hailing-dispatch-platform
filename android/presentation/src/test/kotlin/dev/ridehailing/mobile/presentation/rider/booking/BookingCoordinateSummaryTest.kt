package dev.ridehailing.mobile.presentation.rider.booking

import dev.ridehailing.mobile.domain.map.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class BookingCoordinateSummaryTest {
    private val benThanh = GeoPoint(10.772, 106.698)

    @Test
    fun pickupSummaryUsesSelectedLabelWhenAvailable() {
        assertEquals("Chợ Bến Thành, Quận 1", pickupSummary("Chợ Bến Thành, Quận 1", benThanh))
        assertEquals("Vị trí hiện tại", pickupSummary("Vị trí hiện tại", benThanh))
    }

    @Test
    fun pickupSummaryWithoutLabelNeverShowsRawCoordinates() {
        val summary = pickupSummary(null, benThanh).orEmpty()

        assertEquals("Vị trí đã chọn", summary)
        assertFalse(summary.contains("10.772"))
        assertFalse(summary.contains("106.698"))
        assertFalse(summary.contains(","))
    }

    @Test
    fun dropoffSummaryWithoutLabelNeverShowsRawCoordinates() {
        val summary = dropoffSummary(null, benThanh).orEmpty()

        assertEquals("Điểm đến đã chọn", summary)
        assertFalse(summary.contains("10.772"))
        assertFalse(summary.contains("106.698"))
    }

    @Test
    fun summariesWithoutAPointStayEmpty() {
        assertNull(pickupSummary(null, null))
        assertNull(dropoffSummary(null, null))
        assertNull(pickupSummary("  ", null))
        assertNull(dropoffSummary("", null))
    }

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
