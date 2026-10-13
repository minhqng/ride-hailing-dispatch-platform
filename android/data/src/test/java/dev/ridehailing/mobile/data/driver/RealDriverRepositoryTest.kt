package dev.ridehailing.mobile.data.driver

import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.remote.api.DriverApiService
import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.location.DriverLocationSource
import dev.ridehailing.mobile.domain.location.LocationCaptureConfig
import dev.ridehailing.mobile.domain.location.LocationSample
import java.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Repository proofs for the W05 Driver online/location seam against a real HTTP
 * stack. Uses MockWebServer with the production [HttpClientFactory], Retrofit
 * converter and [RealDriverRepository]; nothing under test is mocked. Scripted
 * envelopes mirror DriverEndpoints.cs codes verbatim.
 */
class RealDriverRepositoryTest {

    private lateinit var server: MockWebServer

    private val fix = LocationSample(
        messageId = "m-1",
        deviceSessionId = "sess-1",
        sequenceNo = 1,
        latitude = 10.7629,
        longitude = 106.6820,
        capturedAt = System.currentTimeMillis(),
        accuracyMeters = 5f
    )

    private val fixSource = object : DriverLocationSource {
        override fun updates(config: LocationCaptureConfig): Flow<LocationSample> = flowOf(fix)
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun repository(source: DriverLocationSource? = fixSource): RealDriverRepository {
        val config = TransportConfig(
            gatewayBaseUrl = server.url("/").toString(),
            isDebug = false,
            connectTimeoutSeconds = 5,
            readTimeoutSeconds = 5,
            writeTimeoutSeconds = 5
        )
        val client = HttpClientFactory.createOkHttpClient(config)
        val retrofit = HttpClientFactory.createRetrofit(config, client)
        return RealDriverRepository(retrofit.create(DriverApiService::class.java), source)
    }

    private fun stateBody(
        driverId: String = "driver-1",
        status: String = "AVAILABLE",
        version: Int = 1
    ): String = """
        {
          "driverId": "$driverId",
          "status": "$status",
          "version": $version,
          "currentTripId": null,
          "currentReservationId": null
        }
    """.trimIndent()

    private fun appError(result: Result<*>): AppError {
        val failure = result.exceptionOrNull()
        assertTrue("Expected typed failure, got success.", failure != null)
        assertTrue(
            "Failures must carry AppErrorException, got ${failure!!::class.simpleName}.",
            failure is AppErrorException
        )
        return (failure as AppErrorException).error
    }

    @Test
    fun `getDriverState maps AVAILABLE snapshot`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(stateBody()))
        val result = repository().getDriverState()
        assertTrue(result.isSuccess)
        val state = result.getOrNull()!!
        assertEquals("driver-1", state.driverId)
        assertEquals(DriverStatus.AVAILABLE, state.status)
        assertEquals(1, state.version)
        val recorded = server.takeRequest()
        assertEquals("/driver/state", recorded.path)
    }

    @Test
    fun `goOnline posts the device fix and maps the transition`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(stateBody()))
        val result = repository().goOnline()
        assertTrue(result.isSuccess)
        assertEquals(DriverStatus.AVAILABLE, result.getOrNull()!!.status)
        val recorded = server.takeRequest()
        assertEquals("/driver/go-online", recorded.path)
        val body = recorded.body.readUtf8()
        assertTrue(body.contains("10.7629"))
    }

    @Test
    fun `goOnline without a location source fails without HTTP`() = runTest {
        val result = repository(source = null).goOnline()
        assertTrue(result.isFailure)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `goOffline posts and maps OFFLINE`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(stateBody(status = "OFFLINE", version = 2)))
        val result = repository().goOffline()
        assertTrue(result.isSuccess)
        assertEquals(DriverStatus.OFFLINE, result.getOrNull()!!.status)
    }

    @Test
    fun `conflict surfaces typed failure, never fabricated state`() = runTest {
        server.enqueue(MockResponse().setResponseCode(409).setBody("""{"code":"STATE_CONFLICT"}"""))
        val result = repository().goOnline(
            latitude = fix.latitude,
            longitude = fix.longitude,
            capturedAt = Instant.ofEpochMilli(fix.capturedAt),
            sequenceNo = fix.sequenceNo
        )
        assertTrue(result.isFailure)
        appError(result)
    }
}
