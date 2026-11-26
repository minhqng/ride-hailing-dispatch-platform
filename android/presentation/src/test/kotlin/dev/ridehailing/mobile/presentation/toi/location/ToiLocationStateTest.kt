package dev.ridehailing.mobile.presentation.toi.location

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.presentation.toi.ToiDemoData
import dev.ridehailing.mobile.presentation.toi.ToiDemoState
import dev.ridehailing.mobile.presentation.toi.ToiDestinationSearchState
import dev.ridehailing.mobile.presentation.toi.ToiPickupSource
import dev.ridehailing.mobile.presentation.toi.ToiPlaceLabels
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendClient
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendRequest
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendResponse
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendSession
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendTransport
import dev.ridehailing.mobile.presentation.toi.geocode.ToiGeocodePlace
import dev.ridehailing.mobile.presentation.toi.geocode.ToiGeocoder
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Fake GPS + fake geocoder proofs. GPS success, permission denial, reverse
 * fallback, search empty/error and CreateRide coordinate forwarding.
 */
class ToiLocationStateTest {
    @Before
    fun resetSharedDemoLocations() {
        ToiDemoData.resetSelectedLocations()
    }

    @After
    fun restoreSharedDemoLocations() {
        ToiDemoData.resetSelectedLocations()
    }

    @Test
    fun `real GPS fix replaces the demo pickup and reverse geocodes a label`() = runBlocking {
        val state = ToiDemoState(geocoder = FakeGeocoder())
        val provider = FakeLocationProvider(
            Result.success(ToiLocationFix(21.0456, 105.8461, accuracyMeters = 9.5)),
        )

        state.refreshPickupLocation(provider)

        assertEquals(21.0456, state.pickup.latitude, 0.0)
        assertEquals(105.8461, state.pickup.longitude, 0.0)
        assertEquals(ToiPickupSource.Gps, state.pickupSource)
        assertFalse(state.isPickupDemo)
        assertEquals("Hồ Gươm, Đinh Tiên Hoàng, Hoàn Kiếm", state.pickupLabel)
        assertEquals(state.pickup, state.route.first())
        assertEquals(state.dropoff, state.route.last())
        assertTrue(state.routeDistanceKm > 0.0)
        assertTrue(state.distanceKm > 0.0)
    }

    @Test
    fun `permission denial keeps the demo point and the demo badge`() = runBlocking {
        val state = ToiDemoState(geocoder = FakeGeocoder())
        val provider = FakeLocationProvider(
            Result.failure(
                ToiLocationException(
                    reason = ToiLocationFailure.PermissionDenied,
                    message = "denied",
                ),
            ),
        )

        state.refreshPickupLocation(provider)

        assertEquals(ToiDemoData.pickup, state.pickup)
        assertEquals(ToiPickupSource.Demo, state.pickupSource)
        assertTrue(state.isPickupDemo)
        assertEquals(ToiDemoData.PICKUP_LABEL, state.pickupLabel)
        assertTrue(state.notice.orEmpty().contains("demo"))
    }

    @Test
    fun `reverse geocode failure shows a human fallback not coordinates`() = runBlocking {
        val state = ToiDemoState(
            geocoder = FakeGeocoder(reverseResult = Result.failure(IllegalStateException("timeout"))),
        )
        val provider = FakeLocationProvider(
            Result.success(ToiLocationFix(21.0456, 105.8461)),
        )

        state.refreshPickupLocation(provider)

        assertEquals(ToiPickupSource.Gps, state.pickupSource)
        assertEquals(ToiPlaceLabels.UNKNOWN_PICKUP, state.pickupLabel)
        assertFalse(state.pickupLabel.contains("21.0456"))
        assertFalse(state.pickupLabel.contains("105.8461"))
    }

    @Test
    fun `OSM search exposes the parsed results`() = runBlocking {
        val expected = listOf(
            ToiGeocodePlace("Lotte Center Hà Nội, Ba Đình, Hà Nội", 21.0313, 105.8128),
        )
        val state = ToiDemoState(
            geocoder = FakeGeocoder(searchResult = Result.success(expected)),
        )

        state.searchDestinations("Lotte")

        assertEquals(ToiDestinationSearchState.Results, state.destinationSearchState)
        assertEquals(expected, state.destinationSearchResults)
    }

    @Test
    fun `OSM search empty and transport error stay distinct`() = runBlocking {
        val empty = ToiDemoState(
            geocoder = FakeGeocoder(searchResult = Result.success(emptyList())),
        )
        empty.searchDestinations("không có")
        assertEquals(ToiDestinationSearchState.Empty, empty.destinationSearchState)

        val failure = ToiDemoState(
            geocoder = FakeGeocoder(searchResult = Result.failure(IllegalStateException("offline"))),
        )
        failure.searchDestinations("Lotte")
        assertEquals(ToiDestinationSearchState.Error, failure.destinationSearchState)
    }

    @Test
    fun `selecting an OSM result sets the real dropoff point and label`() {
        val state = ToiDemoState(geocoder = FakeGeocoder())
        val result = ToiGeocodePlace(
            displayName = "Lotte Center Hà Nội, 54 Liễu Giai, Ba Đình, Hà Nội",
            latitude = 21.0313,
            longitude = 105.8128,
        )

        state.chooseSearchDestination(result)

        assertEquals(21.0313, state.dropoff.latitude, 0.0)
        assertEquals(105.8128, state.dropoff.longitude, 0.0)
        assertEquals("Lotte Center Hà Nội, 54 Liễu Giai, Ba Đình", state.dropoffLabel)
        assertEquals(state.dropoff, state.route.last())
    }

    @Test
    fun `CreateRide forwards the selected GPS pickup and OSM dropoff`() = runBlocking {
        val transport = FakeTransport(
            ToiBackendResponse(
                200,
                """
                {
                  "tripId": "trip-1",
                  "state": "MATCHING",
                  "statusVersion": 1,
                  "pickup": {"latitude": 21.0456, "longitude": 105.8461},
                  "dropoff": {"latitude": 21.0313, "longitude": 105.8128}
                }
                """.trimIndent(),
            ),
        )
        val session = session()
        val state = ToiDemoState(
            backendSession = session,
            backendClient = ToiBackendClient(session, transport = transport),
            geocoder = FakeGeocoder(),
        )
        state.refreshPickupLocation(
            FakeLocationProvider(Result.success(ToiLocationFix(21.0456, 105.8461))),
        )
        state.chooseSearchDestination(
            ToiGeocodePlace("Lotte Center Hà Nội, Ba Đình, Hà Nội", 21.0313, 105.8128),
        )

        state.confirmBooking()
        awaitUntil { transport.requests.any { it.url.endsWith("/rides") } }

        val body = transport.requests.first { it.url.endsWith("/rides") }.body.orEmpty()
        assertTrue(body.contains("\"latitude\":21.0456"))
        assertTrue(body.contains("\"longitude\":105.8461"))
        assertTrue(body.contains("\"latitude\":21.0313"))
        assertTrue(body.contains("\"longitude\":105.8128"))
        assertFalse(body.contains("21.0285"))
    }

    @Test
    fun `driver online uploads a real fix and moves the driver map point`() = runBlocking {
        val transport = FakeTransport(ToiBackendResponse(200, """{"code":"OK"}"""))
        val backendSession = session()
        val reporter = ToiDriverLocationReporter(
            gateway = backendSession.gateway,
            driverToken = backendSession.driverToken,
            deviceSessionId = backendSession.driverSessionId,
            sessionEpoch = backendSession.driverSessionEpoch,
            transport = transport,
        )
        val state = ToiDemoState(
            backendSession = backendSession,
            backendClient = ToiBackendClient(
                backendSession,
                transport = FakeTransport(ToiBackendResponse(200, "{}")),
            ),
            geocoder = FakeGeocoder(),
            locationReporter = reporter,
        )

        state.startDriverLocationReporting(
            FakeLocationProvider(Result.success(ToiLocationFix(21.0501, 105.8412))),
        )
        awaitUntil { transport.requests.any { it.url.endsWith("/driver/location") } }
        awaitUntil { state.driverMapPoint != null && !state.driverLocationIsDemo }
        state.stopDriverLocationReporting()

        val request = transport.requests.first { it.url.endsWith("/driver/location") }
        assertEquals("POST", request.method)
        assertEquals("Bearer driver-jwt", request.headers["Authorization"])
        assertTrue(request.body.orEmpty().contains("\"sessionEpoch\":1"))
        assertTrue(request.body.orEmpty().contains("\"deviceSessionId\":\"session-a\""))
        assertEquals(21.0501, state.driverMapPoint?.latitude ?: 0.0, 0.0)
        assertFalse(state.driverLocationIsDemo)
    }

    private fun session(): ToiBackendSession = ToiBackendSession(
        gateway = "http://10.0.2.2:8080",
        riderToken = "rider-jwt",
        driverToken = "driver-jwt",
        driverId = "driver-a",
        driverSessionEpoch = 1L,
        driverSessionId = "session-a",
    )

    private suspend fun awaitUntil(
        timeoutMillis: Long = 3_000L,
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            delay(10)
        }
        assertTrue("condition not met within $timeoutMillis ms", condition())
    }

    private class FakeLocationProvider(
        private val result: Result<ToiLocationFix>,
    ) : ToiLocationProvider {
        override suspend fun currentLocation(timeoutMillis: Long): Result<ToiLocationFix> = result
    }

    private class FakeGeocoder(
        private val searchResult: Result<List<ToiGeocodePlace>> = Result.success(emptyList()),
        private val reverseResult: Result<String> =
            Result.success("Hồ Gươm, Đinh Tiên Hoàng, Hoàn Kiếm, Hà Nội"),
    ) : ToiGeocoder {
        override suspend fun search(
            query: String,
            limit: Int,
        ): Result<List<ToiGeocodePlace>> = searchResult

        override suspend fun reverse(latitude: Double, longitude: Double): Result<String> =
            reverseResult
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
