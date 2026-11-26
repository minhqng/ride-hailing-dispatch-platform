package dev.ridehailing.mobile.presentation.toi.routing

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.presentation.toi.ToiRouteState
import dev.ridehailing.mobile.presentation.toi.resolveToiRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM proofs for the TỚI Valhalla client. No socket is opened: these pin
 * the polyline decoder, the response shape, and the fallback policy only.
 */
class ToiRoutingClientTest {

    @Test
    fun `polyline6 decodes a known Hanoi pair`() {
        // Encoded with precision 6 from 21.0287/105.8524 -> 21.0313/105.8128.
        val points = decodePolyline6("wtnbg@_~u{hEoaD~ilA")

        assertEquals(2, points.size)
        assertEquals(21.0287, points[0].latitude, 1e-9)
        assertEquals(105.8524, points[0].longitude, 1e-9)
        assertEquals(21.0313, points[1].latitude, 1e-9)
        assertEquals(105.8128, points[1].longitude, 1e-9)
    }

    @Test
    fun `empty polyline is rejected`() {
        assertTrue(runCatching { decodePolyline6("") }.isFailure)
    }

    @Test
    fun `valhalla trip fixture yields summary and geometry`() {
        val body = """
            {
              "trip": {
                "summary": {"length": 4.913, "time": 341},
                "legs": [
                  {"shape": "wtnbg@_~u{hEoaD~ilA", "maneuvers": []}
                ]
              }
            }
        """.trimIndent()

        val route = parseTripResponse(body)

        assertEquals(4.913, route.distanceKm, 0.0)
        assertEquals(341.0, route.durationSeconds, 0.0)
        assertEquals(2, route.points.size)
        assertEquals(21.0287, route.points.first().latitude, 1e-9)
        assertEquals(105.8128, route.points.last().longitude, 1e-9)
    }

    @Test
    fun `trip without route geometry is rejected`() {
        val body = """
            {
              "trip": {
                "summary": {"length": 0.0, "time": 0.0},
                "legs": [{"shape": ""}]
              }
            }
        """.trimIndent()

        assertTrue(runCatching { parseTripResponse(body) }.isFailure)
    }

    @Test
    fun `failed route keeps fallback geometry and flags fallback`() {
        val fallback = listOf(
            GeoPoint(latitude = 21.0287, longitude = 105.8524),
            GeoPoint(latitude = 21.0313, longitude = 105.8128),
        )

        val resolution = resolveToiRoute(
            fallbackRoute = fallback,
            fallbackDistanceKm = 4.3,
            fallbackDurationSeconds = 0.0,
            result = Result.failure(IllegalStateException("offline")),
        )

        assertEquals(fallback, resolution.points)
        assertEquals(4.3, resolution.distanceKm, 0.0)
        assertEquals(0.0, resolution.durationSeconds, 0.0)
        assertEquals(ToiRouteState.Fallback, resolution.state)
        assertEquals("demo", resolution.source)
    }

    @Test
    fun `successful route replaces fallback and reports ready`() {
        val fallback = listOf(GeoPoint(latitude = 21.0287, longitude = 105.8524))
        val routed = ToiRoute(
            points = listOf(
                GeoPoint(latitude = 21.0287, longitude = 105.8524),
                GeoPoint(latitude = 21.0313, longitude = 105.8128),
            ),
            distanceKm = 4.913,
            durationSeconds = 341.0,
        )

        val resolution = resolveToiRoute(
            fallbackRoute = fallback,
            fallbackDistanceKm = 4.3,
            fallbackDurationSeconds = 0.0,
            result = Result.success(routed),
        )

        assertEquals(routed.points, resolution.points)
        assertEquals(4.913, resolution.distanceKm, 0.0)
        assertEquals(341.0, resolution.durationSeconds, 0.0)
        assertEquals(ToiRouteState.Ready, resolution.state)
        assertEquals("valhalla", resolution.source)
        assertFalse(resolution.points.isEmpty())
    }
}
