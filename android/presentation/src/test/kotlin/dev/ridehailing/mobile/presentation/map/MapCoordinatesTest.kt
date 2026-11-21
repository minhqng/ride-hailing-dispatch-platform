package dev.ridehailing.mobile.presentation.map

import dev.ridehailing.mobile.domain.map.GeoPoint
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM proofs for the map tap → [GeoPoint] conversion contract (W14 map
 * slice). The map component is an input device; these tests pin the exact
 * validation, normalization and formatting behavior used by Rider Booking.
 */
class MapCoordinatesTest {

    @Test
    fun `valid tap converts to GeoPoint preserving latitude longitude order`() {
        val point = MapCoordinates.fromTap(latitude = 10.772, longitude = 106.698)
        assertNotNull(point)
        assertEquals(10.772, point!!.latitude, 0.0)
        assertEquals(106.698, point.longitude, 0.0)
    }

    @Test
    fun `non finite input is rejected`() {
        assertNull(MapCoordinates.fromTap(latitude = Double.NaN, longitude = 106.0))
        assertNull(MapCoordinates.fromTap(latitude = 10.0, longitude = Double.NaN))
        assertNull(MapCoordinates.fromTap(latitude = Double.POSITIVE_INFINITY, longitude = 106.0))
        assertNull(MapCoordinates.fromTap(latitude = 10.0, longitude = Double.NEGATIVE_INFINITY))
    }

    @Test
    fun `latitude out of range is rejected not clamped`() {
        assertNull(MapCoordinates.fromTap(latitude = 91.0, longitude = 106.698))
        assertNull(MapCoordinates.fromTap(latitude = -90.5, longitude = 106.698))
    }

    @Test
    fun `longitude wraps into canonical range`() {
        val point = MapCoordinates.fromTap(latitude = 10.0, longitude = 190.0)
        assertNotNull(point)
        assertEquals(-170.0, point!!.longitude, 1e-9)

        val wrappedBack = MapCoordinates.fromTap(latitude = 10.0, longitude = -190.0)
        assertNotNull(wrappedBack)
        assertEquals(170.0, wrappedBack!!.longitude, 1e-9)
    }

    @Test
    fun `normalizeLongitude keeps canonical values unchanged and wraps world copies`() {
        // In-range values must pass through untouched (no floating point drift).
        assertEquals(106.698, MapCoordinates.normalizeLongitude(106.698), 0.0)
        assertEquals(180.0, MapCoordinates.normalizeLongitude(180.0), 0.0)
        assertEquals(0.0, MapCoordinates.normalizeLongitude(360.0), 1e-9)
        assertEquals(-170.0, MapCoordinates.normalizeLongitude(190.0), 1e-9)
    }

    @Test
    fun `formatCoordinate uses dot decimal separator regardless of default locale`() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals("10.772000", MapCoordinates.formatCoordinate(10.772))
            assertEquals("-106.698000", MapCoordinates.formatCoordinate(-106.698))
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun `formatPoint is always latitude then longitude`() {
        val formatted = MapCoordinates.formatPoint(GeoPoint(latitude = 10.772, longitude = 106.698))
        assertEquals("10.772000, 106.698000", formatted)
    }

    @Test
    fun `distinctness tolerates floating noise but not identity`() {
        val a = GeoPoint(10.772, 106.698)
        val b = GeoPoint(10.7720000000001, 106.698)
        assertFalse(MapCoordinates.areDistinct(a, b))

        val c = GeoPoint(10.818, 106.698)
        assertTrue(MapCoordinates.areDistinct(a, c))
    }
}
