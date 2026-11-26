package dev.ridehailing.mobile.presentation.toi

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendClient
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendGeo
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendRequest
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendResponse
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendSession
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendTransport
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendTrip
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The active-trip map must use the authoritative Trip points, never demo markers. */
class ToiActiveTripMapTest {
    @Test
    fun `backend pickup and dropoff reach the map and no driver is drawn`() {
        val trip = ToiBackendTrip(
            tripId = "trip-1",
            state = "DRIVER_ACCEPTED",
            statusVersion = 2,
            pickup = ToiBackendGeo(latitude = 10.7769, longitude = 106.7009),
            dropoff = ToiBackendGeo(latitude = 10.8032, longitude = 106.7169),
        )

        val points = toiActiveTripMapPoints(trip)

        assertEquals(GeoPoint(10.7769, 106.7009), points.pickup)
        assertEquals(GeoPoint(10.8032, 106.7169), points.dropoff)
        assertNull(points.driver)
        assertNotEquals(ToiDemoData.driver, points.driver)
        assertNotEquals(ToiDemoData.pickup, points.pickup)
        assertFalse(points.usesDemoFallback)
    }

    @Test
    fun `state snapshot pickup reaches the map through backend polling`() = runBlocking {
        val tripJson = """
            {
              "tripId": "trip-1",
              "state": "DRIVER_ACCEPTED",
              "statusVersion": 2,
              "pickup": {"latitude": 10.7769, "longitude": 106.7009},
              "dropoff": {"latitude": 10.8032, "longitude": 106.7169}
            }
        """.trimIndent()
        val transport = FakeTransport(ToiBackendResponse(200, tripJson))
        val session = ToiBackendSession(
            gateway = "http://10.0.2.2:8080",
            riderToken = "rider-jwt",
            driverToken = "driver-jwt",
            driverId = "driver-a",
            driverSessionEpoch = 1L,
            driverSessionId = "session-a",
        )
        val state = ToiDemoState(
            backendSession = session,
            backendClient = ToiBackendClient(session, transport = transport),
        )

        state.refreshBackendTrip()
        val points = toiActiveTripMapPoints(state.backendTrip)

        assertEquals(10.7769, points.pickup.latitude, 0.0)
        assertEquals(106.7009, points.pickup.longitude, 0.0)
        assertEquals(10.8032, points.dropoff.latitude, 0.0)
        assertEquals(106.7169, points.dropoff.longitude, 0.0)
        assertNull(points.driver)
        assertFalse(points.usesDemoFallback)
    }

    @Test
    fun `local mode falls back to the labelled demo pair and flags it`() {
        val points = toiActiveTripMapPoints(null)

        assertEquals(ToiDemoData.pickup, points.pickup)
        assertEquals(ToiDemoData.dropoff, points.dropoff)
        assertNull(points.driver)
        assertTrue(points.usesDemoFallback)
    }

    private class FakeTransport(
        private val response: ToiBackendResponse,
    ) : ToiBackendTransport {
        val requests = mutableListOf<ToiBackendRequest>()

        override fun execute(request: ToiBackendRequest): ToiBackendResponse {
            synchronized(requests) { requests += request }
            return response
        }
    }
}
