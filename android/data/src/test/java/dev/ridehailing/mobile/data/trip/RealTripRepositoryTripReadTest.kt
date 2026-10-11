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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Repository proofs for the A-W05 canonical read path
 * (GET /rides/{tripId}) against a real HTTP stack.
 *
 * Uses MockWebServer with the production [HttpClientFactory], Retrofit
 * converter and [RealTripRepository]; nothing under test is mocked.
 * Scripted bodies mirror TripContracts.cs casing and nullable rules verbatim.
 */
class RealTripRepositoryTripReadTest {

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

    private fun repository(): RealTripRepository {
        val config = TransportConfig(
            gatewayBaseUrl = server.url("/").toString(),
            isDebug = false,
            connectTimeoutSeconds = 5,
            readTimeoutSeconds = 10,
            writeTimeoutSeconds = 5
        )
        val client = HttpClientFactory.createOkHttpClient(config)
        val retrofit = HttpClientFactory.createRetrofit(config, client)
        return RealTripRepository(retrofit.create(TripApiService::class.java))
    }

    private fun assignedBody(): String = """
        {
          "tripId": "11111111-1111-1111-1111-111111111111",
          "state": "DRIVER_RESERVED",
          "statusVersion": 5,
          "pickup": {"latitude": 10.772, "longitude": 106.698},
          "dropoff": {"latitude": 10.818, "longitude": 106.652},
          "fare": {"amountMinor": 185000, "currency": "VND", "priceVersion": "v1", "frozenAt": "2026-10-05T09:00:00Z"},
          "matchingRound": 1,
          "assignedDriverId": "driver-w05-a",
          "reservationId": "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa",
          "isPaymentAuthorized": false,
          "createdAt": "2026-10-05T09:00:00Z",
          "lastUpdatedAt": "2026-10-05T09:01:00Z"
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
    fun `getTripById requests canonical path and maps assignment fields`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(assignedBody()))
        val repository = repository()

        val result = repository.getTripById("11111111-1111-1111-1111-111111111111")

        assertTrue(result.isSuccess)
        val recorded = server.takeRequest()
        assertEquals("/rides/11111111-1111-1111-1111-111111111111", recorded.path)
        assertEquals("GET", recorded.method)
        val snapshot = result.getOrNull()!!
        assertEquals("DRIVER_RESERVED", snapshot.state)
        assertEquals("driver-w05-a", snapshot.assignedDriverId)
        assertEquals("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa", snapshot.reservationId)
        assertFalse(snapshot.isPaymentAuthorized)
        assertEquals(5L, snapshot.statusVersion)
        assertEquals(1, snapshot.matchingRound)
        assertEquals(185000L, snapshot.fareAmountMinor)
        assertEquals("VND", snapshot.fareCurrency)
    }

    @Test
    fun `getTripById 404 reads as null without leaking foreign trips`() = runTest {
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"code":"ACTIVE_TRIP_NOT_FOUND"}"""))
        val repository = repository()

        val result = repository.getTripById("99999999-9999-9999-9999-999999999999")

        assertTrue(result.isSuccess)
        assertNull(result.getOrNull())
    }

    @Test
    fun `getTripById 401 surfaces typed auth failure`() = runTest {
        server.enqueue(MockResponse().setResponseCode(401))
        val repository = repository()

        val error = appError(repository.getTripById("11111111-1111-1111-1111-111111111111"))

        assertTrue("Expected Auth, got $error.", error is AppError.Auth)
    }

    @Test
    fun `getTripById legacy payload maps with safe assignment defaults`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "tripId": "11111111-1111-1111-1111-111111111111",
                  "state": "MATCHING",
                  "statusVersion": 1,
                  "pickup": {"latitude": 10.772, "longitude": 106.698},
                  "dropoff": {"latitude": 10.818, "longitude": 106.652},
                  "fare": {"amountMinor": 185000, "currency": "VND", "priceVersion": "v1", "frozenAt": "2026-10-05T09:00:00Z"},
                  "matchingRound": 0,
                  "createdAt": "2026-10-05T09:00:00Z",
                  "lastUpdatedAt": "2026-10-05T09:00:00Z"
                }
                """.trimIndent()
            )
        )
        val repository = repository()

        val result = repository.getTripById("11111111-1111-1111-1111-111111111111")

        assertTrue(result.isSuccess)
        val snapshot = result.getOrNull()!!
        assertNull(snapshot.assignedDriverId)
        assertNull(snapshot.reservationId)
        assertFalse(snapshot.isPaymentAuthorized)
    }
}
