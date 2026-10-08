package dev.ridehailing.mobile.domain.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class GeoPointTest {

    @Test
    fun `valid coordinates instantiate successfully`() {
        val point = GeoPoint(10.7769, 106.7009)
        assertEquals(10.7769, point.latitude, 0.0001)
        assertEquals(106.7009, point.longitude, 0.0001)
    }

    @Test
    fun `boundary coordinates are accepted`() {
        val northPole = GeoPoint(90.0, 0.0)
        val southPole = GeoPoint(-90.0, 0.0)
        val dateLineEast = GeoPoint(0.0, 180.0)
        val dateLineWest = GeoPoint(0.0, -180.0)

        assertEquals(90.0, northPole.latitude, 0.0001)
        assertEquals(-90.0, southPole.latitude, 0.0001)
        assertEquals(180.0, dateLineEast.longitude, 0.0001)
        assertEquals(-180.0, dateLineWest.longitude, 0.0001)
    }

    @Test
    fun `latitude out of bounds throws IllegalArgumentException`() {
        assertThrows(IllegalArgumentException::class.java) {
            GeoPoint(90.0001, 106.7009)
        }
        assertThrows(IllegalArgumentException::class.java) {
            GeoPoint(-90.0001, 106.7009)
        }
    }

    @Test
    fun `longitude out of bounds throws IllegalArgumentException`() {
        assertThrows(IllegalArgumentException::class.java) {
            GeoPoint(10.7769, 180.0001)
        }
        assertThrows(IllegalArgumentException::class.java) {
            GeoPoint(10.7769, -180.0001)
        }
    }
}
