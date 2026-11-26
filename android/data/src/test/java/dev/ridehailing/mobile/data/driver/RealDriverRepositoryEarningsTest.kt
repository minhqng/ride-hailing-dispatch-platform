package dev.ridehailing.mobile.data.driver

import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.remote.api.DriverApiService
import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** HTTP proofs for the Trip-owned Driver earnings projection. */
class RealDriverRepositoryEarningsTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun repository(): RealDriverRepository {
        val config = TransportConfig(
            gatewayBaseUrl = server.url("/").toString(),
            isDebug = false,
            connectTimeoutSeconds = 5,
            readTimeoutSeconds = 5,
            writeTimeoutSeconds = 5
        )
        val client = HttpClientFactory.createOkHttpClient(config)
        val api = HttpClientFactory.createRetrofit(config, client).create(DriverApiService::class.java)
        return RealDriverRepository(api)
    }

    private fun summaryBody(): String = """
        {
          "driverId": "driver-a",
          "currency": "VND",
          "from": "2026-10-29T00:00:00Z",
          "to": "2026-11-28T00:00:00Z",
          "completedTrips": 3,
          "paymentAuthorizedTrips": 2,
          "capturedTrips": 1,
          "grossFareMinor": 450000,
          "tipsMinor": 30000,
          "totalMinor": 480000,
          "byServiceTier": [
            {"serviceTier": "CAR", "trips": 2, "grossFareMinor": 300000, "tipsMinor": 20000, "totalMinor": 320000},
            {"serviceTier": "MOTORBIKE", "trips": 1, "grossFareMinor": 150000, "tipsMinor": 10000, "totalMinor": 160000}
          ]
        }
    """.trimIndent()

    private fun dailyBody(): String = """
        {
          "driverId": "driver-a",
          "currency": "VND",
          "from": "2026-10-29T00:00:00Z",
          "to": "2026-11-28T00:00:00Z",
          "days": [
            {"date": "2026-11-27", "trips": 2, "paymentAuthorizedTrips": 1, "capturedTrips": 1, "grossFareMinor": 300000, "tipsMinor": 20000, "totalMinor": 320000},
            {"date": "2026-11-26", "trips": 1, "paymentAuthorizedTrips": 1, "capturedTrips": 0, "grossFareMinor": 150000, "tipsMinor": 10000, "totalMinor": 160000}
          ]
        }
    """.trimIndent()

    @Test
    fun `summary maps gross fare tips and tier breakdown`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(summaryBody()))

        val summary = repository().getEarningsSummary(30).getOrThrow()

        assertEquals(3, summary.completedTrips)
        assertEquals(450000L, summary.grossFareMinor)
        assertEquals(30000L, summary.tipsMinor)
        assertEquals(480000L, summary.totalMinor)
        assertEquals(2, summary.byServiceTier.size)
        assertEquals("/driver/earnings/summary?days=30", server.takeRequest().path)
    }

    @Test
    fun `daily maps newest-first day buckets`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(dailyBody()))

        val daily = repository().getDailyEarnings(7).getOrThrow()

        assertEquals(2, daily.days.size)
        assertEquals("2026-11-27", daily.days[0].date)
        assertEquals(320000L, daily.days[0].totalMinor)
        assertEquals("/driver/earnings/daily?days=7", server.takeRequest().path)
    }

    @Test
    fun `earnings server failure is typed`() = runTest {
        server.enqueue(MockResponse().setResponseCode(500).setBody("""{"code":"INFRASTRUCTURE_ERROR","message":"x","retryDirective":"RETRY_SAME_COMMAND"}"""))

        val error = (repository().getEarningsSummary(30).exceptionOrNull() as AppErrorException).error

        assertTrue(error is AppError.Transient)
    }

    @Test
    fun `missing earnings endpoint stays unsupported instead of zero income`() = runTest {
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"code":"ACTIVE_TRIP_NOT_FOUND","message":"x","retryDirective":"DO_NOT_RETRY"}"""))

        val failure = repository().getDailyEarnings(30).exceptionOrNull()

        assertTrue(failure is UnsupportedOperationException)
    }
}
