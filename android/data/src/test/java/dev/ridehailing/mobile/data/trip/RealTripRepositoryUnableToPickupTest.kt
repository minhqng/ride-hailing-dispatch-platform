package dev.ridehailing.mobile.data.trip

import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.remote.api.TripApiService
import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import dev.ridehailing.mobile.data.remote.mapper.ErrorEnvelopeMapper
import dev.ridehailing.mobile.domain.error.AppCapability
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.error.RetryDirective
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * `POST /rides/{tripId}/unable-to-pickup` is mapped only when the backend runs
 * with `ReplacementTransport:Enabled` on, and a default deployment leaves it off
 * (DEC-W11-REPLACEMENT-TRANSPORT, "Default deny on both sides"). A Driver who
 * genuinely cannot find the Rider therefore hit a terminal "Resource not found."
 * that is indistinguishable from a bug.
 *
 * The repository must answer an absent capability instead, and must do so only
 * for this route: every other 404 keeps the generic terminal mapping, and every
 * other status on this route keeps its current meaning.
 */
class RealTripRepositoryUnableToPickupTest {

    private lateinit var server: MockWebServer
    private lateinit var repository: RealTripRepository

    private companion object {
        const val TRIP_ID = "11111111-1111-1111-1111-111111111111"
        const val DRIVER_ID = "driver-w11-a"
        const val RESERVATION_ID = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"
        const val ROUND = 1
        const val VERSION = 5L
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        val config = TransportConfig(
            gatewayBaseUrl = server.url("/").toString(),
            isDebug = false,
            connectTimeoutSeconds = 5,
            readTimeoutSeconds = 10,
            writeTimeoutSeconds = 5
        )
        val client = HttpClientFactory.createOkHttpClient(config)
        repository = RealTripRepository(
            HttpClientFactory.createRetrofit(config, client).create(TripApiService::class.java)
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `a 404 on the rescue route reports an absent capability, not a missing resource`() = runTest {
        server.enqueue(jsonResponse(200, assignedDriverTripBody()))
        server.enqueue(MockResponse().setResponseCode(404))

        val failure = repository.reportUnableToPickup(TRIP_ID, VERSION, DRIVER_ID, RESERVATION_ID, ROUND)
            .exceptionOrNull()

        val appError = (failure as AppErrorException).error
        assertFalse(
            "a 404 here must not read as a generic terminal result",
            appError is AppError.Terminal
        )
        assertTrue("expected a capability outcome, got $appError", appError is AppError.CapabilityUnavailable)
        appError as AppError.CapabilityUnavailable
        assertEquals(AppCapability.RIDE_RESCUE, appError.capability)
        assertEquals(
            "an absent route must never be retried",
            RetryDirective.DO_NOT_RETRY,
            appError.retryDirective
        )
        // The authoritative read plus exactly one command: no retry loop.
        assertEquals(2, server.requestCount)
        assertEquals("/driver/rides/$TRIP_ID", server.takeRequest().path)
        assertEquals("/rides/$TRIP_ID/unable-to-pickup", server.takeRequest().path)
    }

    @Test
    fun `a 404 carrying the active-trip envelope stays the truthful outcome`() = runTest {
        // The mapped route answers ACTIVE_TRIP_NOT_FOUND with an envelope when the
        // Trip really is gone: the Driver needs that answer (and its Retry), not
        // "this feature does not exist".
        server.enqueue(jsonResponse(200, assignedDriverTripBody()))
        server.enqueue(jsonResponse(
            404,
            """{"code":"ACTIVE_TRIP_NOT_FOUND","message":"No active trip.","retryDirective":"DO_NOT_RETRY"}"""
        ))

        val failure = repository.reportUnableToPickup(TRIP_ID, VERSION, DRIVER_ID, RESERVATION_ID, ROUND)
            .exceptionOrNull()

        val appError = (failure as AppErrorException).error
        assertFalse(
            "a mapped 404 must never be reported as an absent capability",
            appError is AppError.CapabilityUnavailable
        )
        assertTrue("expected the generic terminal mapping, got $appError", appError is AppError.Terminal)
        assertEquals("No active trip.", appError.message)
    }

    @Test
    fun `a 404 with an unparseable body still reads as an absent route`() = runTest {
        // No envelope means the unmapped shape, whatever the body contains.
        server.enqueue(jsonResponse(200, assignedDriverTripBody()))
        server.enqueue(MockResponse().setResponseCode(404).setBody("not-an-envelope"))

        val failure = repository.reportUnableToPickup(TRIP_ID, VERSION, DRIVER_ID, RESERVATION_ID, ROUND)
            .exceptionOrNull()

        assertTrue(
            "an unparseable 404 is the unmapped-route shape",
            (failure as AppErrorException).error is AppError.CapabilityUnavailable
        )
    }

    @Test
    fun `a 409 on the rescue route still maps to the existing conflict`() = runTest {
        server.enqueue(jsonResponse(200, assignedDriverTripBody()))
        server.enqueue(MockResponse().setResponseCode(409))

        val failure = repository.reportUnableToPickup(TRIP_ID, VERSION, DRIVER_ID, RESERVATION_ID, ROUND)
            .exceptionOrNull()

        val appError = (failure as AppErrorException).error
        assertTrue("expected Conflict, got $appError", appError is AppError.Conflict)
        assertEquals(RetryDirective.REFRESH_RESOURCE, appError.retryDirective)
    }

    @Test
    fun `a 503 on the rescue route still maps to an unknown mutation outcome`() = runTest {
        server.enqueue(jsonResponse(200, assignedDriverTripBody()))
        server.enqueue(MockResponse().setResponseCode(503))

        val failure = repository.reportUnableToPickup(TRIP_ID, VERSION, DRIVER_ID, RESERVATION_ID, ROUND)
            .exceptionOrNull()

        val appError = (failure as AppErrorException).error
        assertTrue("expected UnknownOutcome, got $appError", appError is AppError.UnknownOutcome)
        assertEquals(RetryDirective.RECONCILE_EXISTING, appError.retryDirective)
    }

    @Test
    fun `a successful rescue still returns the canonical snapshot`() = runTest {
        server.enqueue(jsonResponse(200, assignedDriverTripBody()))
        server.enqueue(jsonResponse(200, assignedDriverTripBody().replace("\"DRIVER_ACCEPTED\"", "\"RECOVERING\"")))

        val snapshot = repository
            .reportUnableToPickup(TRIP_ID, VERSION, DRIVER_ID, RESERVATION_ID, ROUND)
            .getOrThrow()

        assertEquals("RECOVERING", snapshot.state)
        assertEquals(TRIP_ID, snapshot.tripId)
    }

    @Test
    fun `the generic 404 mapping stays terminal for every other caller`() {
        val appError = ErrorEnvelopeMapper.mapHttpError(404, null)
        assertTrue("generic 404 must stay terminal, got $appError", appError is AppError.Terminal)
        assertEquals("Resource not found.", appError.message)
        assertEquals(RetryDirective.DO_NOT_RETRY, appError.retryDirective)
        assertFalse(
            "the generic mapper must never invent a capability outcome",
            appError is AppError.CapabilityUnavailable
        )
    }

    private fun assignedDriverTripBody(): String = """
        {
          "tripId": "$TRIP_ID",
          "state": "DRIVER_ACCEPTED",
          "statusVersion": $VERSION,
          "pickup": {"latitude": 10.772, "longitude": 106.698},
          "dropoff": {"latitude": 10.818, "longitude": 106.652},
          "fare": {"amountMinor": 185000, "currency": "VND", "priceVersion": "v1", "frozenAt": "2026-10-05T09:00:00Z"},
          "matchingRound": $ROUND,
          "assignedDriverId": "$DRIVER_ID",
          "reservationId": "$RESERVATION_ID",
          "isPaymentAuthorized": false,
          "createdAt": "2026-10-05T09:00:00Z",
          "lastUpdatedAt": "2026-10-05T09:01:00Z"
        }
    """.trimIndent()

    private fun jsonResponse(code: Int, body: String): MockResponse =
        MockResponse()
            .setResponseCode(code)
            .setHeader("Content-Type", "application/json")
            .setBody(body)
}
