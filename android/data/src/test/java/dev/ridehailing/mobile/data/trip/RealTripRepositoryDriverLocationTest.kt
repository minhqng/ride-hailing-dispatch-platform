package dev.ridehailing.mobile.data.trip

import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.remote.api.TripApiService
import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * HTTP proofs for the Rider driver-location read:
 * 200 -> snapshot, 404 -> null (hide marker), every other outcome -> failure.
 */
class RealTripRepositoryDriverLocationTest {

    private val server = MockWebServer()

    @Before
    fun setUp() {
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun repository(isDriverSession: Boolean = false): RealTripRepository {
        val config = TransportConfig(
            gatewayBaseUrl = server.url("/").toString(),
            isDebug = false,
            connectTimeoutSeconds = 5,
            readTimeoutSeconds = 10,
            writeTimeoutSeconds = 5,
        )
        val retrofit = HttpClientFactory.createRetrofit(
            config,
            HttpClientFactory.createOkHttpClient(config),
        )
        return RealTripRepository(
            retrofit.create(TripApiService::class.java),
            isDriverSession = { isDriverSession },
        )
    }

    @Test
    fun `200 maps the real driver location and uses the canonical path`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """
                    {"driverId":"driver-1","latitude":10.776,"longitude":106.700,
                     "capturedAt":"2026-11-27T10:00:00Z","accuracyMeters":4.5,"status":"STARTED"}
                    """.trimIndent()
                )
        )

        val result = repository().getDriverLocation("trip-1")

        val snapshot = result.getOrThrow()!!
        assertEquals("driver-1", snapshot.driverId)
        assertEquals(10.776, snapshot.point.latitude, 0.0)
        assertEquals(106.700, snapshot.point.longitude, 0.0)
        assertEquals("2026-11-27T10:00:00Z", snapshot.capturedAt)
        assertEquals(4.5, snapshot.accuracyMeters!!, 0.0)
        assertEquals("STARTED", snapshot.status)
        val request = server.takeRequest()
        assertEquals("/rides/trip-1/driver-location", request.path)
        assertEquals("GET", request.method)
    }

    @Test
    fun `404 DRIVER_LOCATION_UNAVAILABLE reads as null and hides the marker`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(404)
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """{"code":"DRIVER_LOCATION_UNAVAILABLE","message":"No location","retryDirective":"DO_NOT_RETRY"}"""
                )
        )

        val result = repository().getDriverLocation("trip-1")

        assertTrue(result.isSuccess)
        assertNull(result.getOrNull())
    }

    @Test
    fun `server failure stays a typed failure`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(503)
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """{"code":"DRIVER_LOCATION_UNAVAILABLE","message":"Unavailable","retryDirective":"DO_NOT_RETRY"}"""
                )
        )

        val result = repository().getDriverLocation("trip-1")

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is AppErrorException)
        assertNull(result.getOrNull())
    }

    @Test
    fun `invalid coordinates fail instead of producing a fallback point`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """{"driverId":"driver-1","latitude":120.0,"longitude":106.7}"""
                )
        )

        val result = repository().getDriverLocation("trip-1")

        assertTrue(result.isFailure)
        assertNull(result.getOrNull())
    }

    @Test
    fun `driver session cannot read the Rider location surface`() = runTest {
        val result = repository(isDriverSession = true).getDriverLocation("trip-1")

        assertTrue(result.isFailure)
        val error = (result.exceptionOrNull() as AppErrorException).error
        assertTrue(error is AppError.Permission)
        assertEquals(0, server.requestCount)
    }
}
