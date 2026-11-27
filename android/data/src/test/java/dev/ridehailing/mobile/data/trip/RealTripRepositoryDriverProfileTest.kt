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
 * HTTP proofs for the Rider driver-profile read:
 * 200 -> nullable profile, 404 -> null (hide card), failure -> typed failure.
 */
class RealTripRepositoryDriverProfileTest {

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
    fun `200 maps the real profile and uses the canonical path`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """
                    {"driverId":"driver-1","displayName":"Nguyễn Minh",
                     "vehicleModel":"Toyota Vios","vehicleColor":"Trắng",
                     "vehiclePlate":"51A-123.45","ratingAverage":4.8,"ratingCount":12}
                    """.trimIndent()
                )
        )

        val result = repository().getDriverProfile("trip-1")

        val profile = result.getOrThrow()!!
        assertEquals("driver-1", profile.driverId)
        assertEquals("Nguyễn Minh", profile.displayName)
        assertEquals("Toyota Vios", profile.vehicleModel)
        assertEquals("Trắng", profile.vehicleColor)
        assertEquals("51A-123.45", profile.vehiclePlate)
        assertEquals(4.8, profile.ratingAverage!!, 0.0)
        assertEquals(12, profile.ratingCount)
        val request = server.takeRequest()
        assertEquals("/rides/trip-1/driver-profile", request.path)
        assertEquals("GET", request.method)
    }

    @Test
    fun `200 with null fields keeps them null`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """{"driverId":"driver-1","displayName":null,"vehicleModel":null,
                     "vehicleColor":null,"vehiclePlate":null,"ratingAverage":null,"ratingCount":0}"""
                )
        )

        val profile = repository().getDriverProfile("trip-1").getOrThrow()!!

        assertNull(profile.displayName)
        assertNull(profile.vehicleModel)
        assertNull(profile.vehicleColor)
        assertNull(profile.vehiclePlate)
        assertNull(profile.ratingAverage)
    }

    @Test
    fun `404 DRIVER_PROFILE_UNAVAILABLE reads as null and hides the card`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(404)
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """{"code":"DRIVER_PROFILE_UNAVAILABLE","message":"Unavailable","retryDirective":"DO_NOT_RETRY"}"""
                )
        )

        val result = repository().getDriverProfile("trip-1")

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
                    """{"code":"INFRASTRUCTURE_ERROR","message":"Unavailable","retryDirective":"RETRY_SAME_COMMAND"}"""
                )
        )

        val result = repository().getDriverProfile("trip-1")

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is AppErrorException)
        assertNull(result.getOrNull())
    }

    @Test
    fun `driver session cannot read the Rider profile surface`() = runTest {
        val result = repository(isDriverSession = true).getDriverProfile("trip-1")

        assertTrue(result.isFailure)
        val error = (result.exceptionOrNull() as AppErrorException).error
        assertTrue(error is AppError.Permission)
        assertEquals(0, server.requestCount)
    }
}
