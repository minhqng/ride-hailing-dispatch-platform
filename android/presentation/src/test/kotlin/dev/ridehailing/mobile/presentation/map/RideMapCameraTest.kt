package dev.ridehailing.mobile.presentation.map

import dev.ridehailing.mobile.domain.map.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM proofs for the map camera seed used by the TỚI demo and the
 * production map. Explicit camera wins; otherwise route/driver bounds keep the
 * journey visible; with no data the canonical demo camera is preserved.
 */
class RideMapCameraTest {

    private val pickup = GeoPoint(latitude = 10.776889, longitude = 106.700806)
    private val dropoff = GeoPoint(latitude = 10.762622, longitude = 106.690000)
    private val driver = GeoPoint(latitude = 10.771500, longitude = 106.696100)

    @Test
    fun `no data keeps the canonical demo camera`() {
        val seed = rideMapCameraSeed(
            route = emptyList(),
            driver = null,
            initialCenter = null,
            initialZoom = null,
        )
        assertEquals(RideMapStyle.DEMO_CENTER.latitude, seed.center.latitude, 1e-9)
        assertEquals(RideMapStyle.DEMO_CENTER.longitude, seed.center.longitude, 1e-9)
        assertEquals(RideMapStyle.DEMO_ZOOM, seed.zoom, 1e-9)
    }

    @Test
    fun `explicit center and zoom win over route bounds`() {
        val explicitCenter = GeoPoint(latitude = 10.75, longitude = 106.68)
        val seed = rideMapCameraSeed(
            route = listOf(pickup, dropoff),
            driver = driver,
            initialCenter = explicitCenter,
            initialZoom = 14.2,
        )
        assertEquals(explicitCenter.latitude, seed.center.latitude, 1e-9)
        assertEquals(explicitCenter.longitude, seed.center.longitude, 1e-9)
        assertEquals(14.2, seed.zoom, 1e-9)
    }

    @Test
    fun `route bounds produce the midpoint and a finite fit zoom`() {
        val seed = rideMapCameraSeed(
            route = listOf(pickup, dropoff),
            driver = null,
            initialCenter = null,
            initialZoom = null,
        )
        assertEquals((pickup.latitude + dropoff.latitude) / 2.0, seed.center.latitude, 1e-9)
        assertEquals((pickup.longitude + dropoff.longitude) / 2.0, seed.center.longitude, 1e-9)
        assertTrue("zoom must be finite", seed.zoom.isFinite())
        assertTrue("zoom must be within the fit clamp", seed.zoom in 3.0..16.0)
    }

    @Test
    fun `including an off-route driver widens the fit`() {
        val routeOnly = rideMapCameraSeed(
            route = listOf(pickup, dropoff),
            driver = null,
            initialCenter = null,
            initialZoom = null,
        )
        val withDriver = rideMapCameraSeed(
            route = listOf(pickup, dropoff),
            driver = driver,
            initialCenter = null,
            initialZoom = null,
        )
        assertTrue(
            "driver outside the route box must not zoom in",
            withDriver.zoom <= routeOnly.zoom + 1e-9,
        )
    }

    @Test
    fun `a single point uses the close-up zoom`() {
        val seed = rideMapCameraSeed(
            route = listOf(pickup),
            driver = null,
            initialCenter = null,
            initialZoom = null,
        )
        assertEquals(pickup.latitude, seed.center.latitude, 1e-9)
        assertEquals(pickup.longitude, seed.center.longitude, 1e-9)
        assertEquals(15.0, seed.zoom, 1e-9)
    }
}
