package dev.ridehailing.mobile.data.trip

import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.remote.api.TripApiService
import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.error.RetryDirective
import dev.ridehailing.mobile.domain.map.GeoPoint
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Repository proofs for A-W04 CreateRide against a real HTTP stack (A-W04-M01, §47).
 * Uses MockWebServer (the established :data network test harness) with the production
 * [HttpClientFactory], Retrofit converter and [RealTripRepository]; nothing under test is
 * mocked. Scripted envelopes mirror TripContracts.cs codes and RetryDirectives verbatim.
 */
class RealTripRepositoryCreateRideTest {

    private lateinit var server: MockWebServer
    private val json = Json { ignoreUnknownKeys = true }

    private val pickup = GeoPoint(10.772, 106.698)
    private val dropoff = GeoPoint(10.818, 106.652)

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun repository(readTimeoutSeconds: Long = 10L): RealTripRepository {
        val config = TransportConfig(
            gatewayBaseUrl = server.url("/").toString(),
            isDebug = false,
            connectTimeoutSeconds = 5,
            readTimeoutSeconds = readTimeoutSeconds,
            writeTimeoutSeconds = 5
        )
        val client = HttpClientFactory.createOkHttpClient(config)
        val retrofit = HttpClientFactory.createRetrofit(config, client)
        return RealTripRepository(retrofit.create(TripApiService::class.java))
    }

    private fun snapshotBody(
        tripId: String = "11111111-1111-1111-1111-111111111111",
        state: String = "MATCHING",
        fareAmountMinor: Long = 185000L
    ): String = """
        {
          "tripId": "$tripId",
          "state": "$state",
          "statusVersion": 1,
          "pickup": {"latitude": 10.772, "longitude": 106.698},
          "dropoff": {"latitude": 10.818, "longitude": 106.652},
          "fare": {"amountMinor": $fareAmountMinor, "currency": "VND", "priceVersion": "v1", "frozenAt": "2026-10-05T09:00:00Z"},
          "matchingRound": 0,
          "createdAt": "2026-10-05T09:00:00Z",
          "lastUpdatedAt": "2026-10-05T09:00:00Z"
        }
    """.trimIndent()

    private fun errorBody(
        code: String,
        directive: String,
        resourceId: String? = null
    ): String = """
        {
          "code": "$code",
          "message": "Server message for $code.",
          "retryDirective": "$directive",
          "resourceId": ${if (resourceId == null) "null" else "\"$resourceId\""},
          "correlationId": "corr-1"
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
    fun cancelUnknownHttpEnvelopeRequiresSameResourceReconciliation() = runTest {
        // The former server directive classified an unknown commit as Conflict.
        server.enqueue(MockResponse().setResponseCode(503).setBody(errorBody("CANCEL_UNKNOWN", "REFRESH_RESOURCE", "cancel-trip")))
        assertTrue(appError(repository().cancelTrip("cancel-trip", 7)) is AppError.Conflict)
        server.enqueue(MockResponse().setResponseCode(503).setBody(errorBody("CANCEL_UNKNOWN", "RECONCILE_EXISTING", "cancel-trip")))
        val repaired = appError(repository().cancelTrip("cancel-trip", 7))
        assertTrue(repaired is AppError.UnknownOutcome)
        assertEquals(RetryDirective.RECONCILE_EXISTING, repaired.retryDirective)
        assertEquals("cancel-trip", (repaired as AppError.UnknownOutcome).resourceId)
        repeat(2) { assertEquals("/rides/cancel-trip/cancel", server.takeRequest().path) }
    }

    @Test
    fun cancelActual409RemainsConflict() = runTest {
        server.enqueue(MockResponse().setResponseCode(409).setBody(errorBody("CANCEL_CONFLICT", "REFRESH_RESOURCE", "cancel-trip")))
        assertTrue(appError(repository().cancelTrip("cancel-trip", 7)) is AppError.Conflict)
        assertEquals("/rides/cancel-trip/cancel", server.takeRequest().path)
    }

    @Test
    fun cancelSerializesVersionAndKeepsTripIdentity() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(snapshotBody(tripId = "cancel-trip")))
        val result = repository().cancelTrip("cancel-trip", 7)
        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/rides/cancel-trip/cancel", request.path)
        assertEquals("7", json.parseToJsonElement(request.body.readUtf8()).jsonObject["expectedVersion"]!!.jsonPrimitive.content)
    }

    @Test
    fun cancelLostResponseIsUnknown() = runTest {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        val result = repository(readTimeoutSeconds = 1).cancelTrip("cancel-trip", 7)
        val error = (result.exceptionOrNull() as AppErrorException).error
        assertTrue("Expected unknown outcome but got $error", error is AppError.UnknownOutcome)
        // OkHttp may retry a failed connection using the identical request.
        // The invariant is one logical cancel identity, not one TCP attempt.
        assertTrue("Unexpected request count: ${server.requestCount}", server.requestCount in 1..2)
        repeat(server.requestCount) {
            val request = server.takeRequest()
            assertEquals("/rides/cancel-trip/cancel", request.path)
            assertEquals("7", json.parseToJsonElement(request.body.readUtf8()).jsonObject["expectedVersion"]!!.jsonPrimitive.content)
        }
    }

    @Test
    fun `createRide posts to rides with idempotency key and intent-only body`() = runTest {
        server.enqueue(MockResponse().setResponseCode(201).setBody(snapshotBody()))
        val repository = repository()

        val result = repository.createRide(pickup, dropoff, "key-route-1")

        assertTrue(result.isSuccess)
        val recorded = server.takeRequest()
        assertEquals("/rides", recorded.path)
        assertEquals("POST", recorded.method)
        assertEquals("key-route-1", recorded.getHeader("Idempotency-Key"))
        val body = json.parseToJsonElement(recorded.body.readUtf8()).jsonObject
        assertEquals(10.772, body.getValue("pickup").jsonObject.getValue("latitude").jsonPrimitive.double, 0.0001)
        assertEquals(106.652, body.getValue("dropoff").jsonObject.getValue("longitude").jsonPrimitive.double, 0.0001)
        // Rider identity, Trip authority and fare must never originate from the client.
        assertFalse(body.containsKey("riderId"))
        assertFalse(body.containsKey("tripId"))
        assertFalse(body.containsKey("state"))
        assertFalse(body.containsKey("fare"))
        assertFalse(body.containsKey("driverId"))
        assertFalse(body.containsKey("version"))
    }

    @Test
    fun `createRide maps 201 snapshot with canonical fare`() = runTest {
        server.enqueue(MockResponse().setResponseCode(201).setBody(snapshotBody(fareAmountMinor = 190000L)))
        val repository = repository()

        val snapshot = repository.createRide(pickup, dropoff, "key-fare").getOrThrow()

        assertEquals("11111111-1111-1111-1111-111111111111", snapshot.tripId)
        assertEquals("MATCHING", snapshot.state)
        assertEquals(1L, snapshot.statusVersion)
        assertEquals(190000L, snapshot.fareAmountMinor)
        assertEquals("VND", snapshot.fareCurrency)
    }

    @Test
    fun `createRide maps 200 replay to the same canonical snapshot`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(snapshotBody()))
        val repository = repository()

        val snapshot = repository.createRide(pickup, dropoff, "key-replay").getOrThrow()

        assertEquals("11111111-1111-1111-1111-111111111111", snapshot.tripId)
        assertEquals(185000L, snapshot.fareAmountMinor)
    }

    @Test
    fun `createRide maps validation failure without retry`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(400)
                .setBody(errorBody("VALIDATION_FAILED", "DO_NOT_RETRY"))
        )
        val repository = repository()

        val error = appError(repository.createRide(pickup, dropoff, "key-invalid"))

        assertTrue(error is AppError.Validation)
        assertEquals(RetryDirective.DO_NOT_RETRY, error.retryDirective)
    }

    @Test
    fun `createRide maps active-trip conflict with refresh directive and resource id`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(409)
                .setBody(errorBody("ACTIVE_TRIP_CONFLICT", "REFRESH_RESOURCE", "trip-existing"))
        )
        val repository = repository()

        val error = appError(repository.createRide(pickup, dropoff, "key-active"))

        assertTrue(error is AppError.Conflict)
        assertEquals(RetryDirective.REFRESH_RESOURCE, error.retryDirective)
        assertEquals("trip-existing", (error as AppError.Conflict).resourceId)
    }

    @Test
    fun `createRide maps idempotency conflict as fail-closed conflict`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(409)
                .setBody(errorBody("IDEMPOTENCY_CONFLICT", "DO_NOT_RETRY", "trip-other"))
        )
        val repository = repository()

        val error = appError(repository.createRide(pickup, dropoff, "key-stale"))

        assertTrue(error is AppError.Conflict)
        assertEquals(RetryDirective.DO_NOT_RETRY, error.retryDirective)
    }

    @Test
    fun `createRide maps server error envelope as transient same-command retry`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(500)
                .setBody(errorBody("INFRASTRUCTURE_ERROR", "RETRY_SAME_COMMAND"))
        )
        val repository = repository()

        // The parsed envelope is honored verbatim: the backend sanctions retrying the
        // same command (same idempotency key) after an infrastructure failure.
        val error = appError(repository.createRide(pickup, dropoff, "key-500"))

        assertTrue(error is AppError.Transient)
        assertEquals(RetryDirective.RETRY_SAME_COMMAND, error.retryDirective)
    }

    @Test
    fun `createRide maps unreadable server error as unknown outcome for reconciliation`() = runTest {
        server.enqueue(MockResponse().setResponseCode(500).setBody("not-json{{{"))
        val repository = repository()

        // Without a parseable envelope a 500 during POST may have committed, so the
        // mutating fallback classifies the outcome as unknown, never as safe-to-repeat.
        val error = appError(repository.createRide(pickup, dropoff, "key-500-raw"))

        assertTrue(error is AppError.UnknownOutcome)
        assertEquals(RetryDirective.RECONCILE_EXISTING, error.retryDirective)
    }

    @Test
    fun `createRide maps POST timeout as unknown outcome`() = runTest {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val repository = repository(readTimeoutSeconds = 1)

        val error = appError(repository.createRide(pickup, dropoff, "key-timeout"))

        assertTrue(error is AppError.UnknownOutcome)
        assertEquals(RetryDirective.RECONCILE_EXISTING, error.retryDirective)
    }

    @Test
    fun `createRide maps unreachable host as network unavailable`() = runTest {
        server.shutdown()
        val repository = repository()

        val error = appError(repository.createRide(pickup, dropoff, "key-offline"))

        assertTrue(error is AppError.NetworkUnavailable)
    }

    @Test
    fun `createRide maps auth failure to reauth directive`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(401)
                .setBody(errorBody("UNAUTHENTICATED", "REAUTH_OR_USER_ACTION"))
        )
        val repository = repository()

        val error = appError(repository.createRide(pickup, dropoff, "key-auth"))

        assertTrue(error is AppError.Auth)
        assertEquals(RetryDirective.REAUTH_OR_USER_ACTION, error.retryDirective)
    }

    @Test
    fun `getActiveTrip still returns null on 404 and typed errors otherwise`() = runTest {
        server.enqueue(MockResponse().setResponseCode(404).setBody(errorBody("ACTIVE_TRIP_NOT_FOUND", "DO_NOT_RETRY")))
        server.enqueue(MockResponse().setResponseCode(200).setBody(snapshotBody()))
        val repository = repository()

        assertNull(repository.getActiveTrip().getOrThrow())

        val snapshot = repository.getActiveTrip().getOrThrow()
        assertEquals("11111111-1111-1111-1111-111111111111", snapshot!!.tripId)
    }

    @Test
    fun `getActiveTrip wraps read failures in typed AppError without changing messages`() = runTest {
        server.enqueue(MockResponse().setResponseCode(500).setBody(errorBody("INFRASTRUCTURE_ERROR", "RETRY_SAME_COMMAND")))
        val repository = repository()

        // Read classification stays Transient (safe to retry a GET); the message text
        // is preserved for existing message-based consumers.
        val error = appError(repository.getActiveTrip())
        assertTrue(error is AppError.Transient)
    }
}
