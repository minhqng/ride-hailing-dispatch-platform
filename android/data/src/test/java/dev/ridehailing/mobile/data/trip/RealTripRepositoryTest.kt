package dev.ridehailing.mobile.data.trip

import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.remote.api.TripApiService
import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.error.RetryDirective
import dev.ridehailing.mobile.domain.trip.PaymentReceiptState
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Real Retrofit/HTTP request contracts, with an isolated mock server (not backend E2E). */
class RealTripRepositoryTest {
    private val server = MockWebServer()
    private lateinit var repository: RealTripRepository
    private val tripId = "11111111-1111-1111-1111-111111111111"
    private val reservation = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"

    @Before fun setup() {
        server.start()
        val config = TransportConfig(gatewayBaseUrl = server.url("/").toString(), isDebug = true)
        val retrofit = HttpClientFactory.createRetrofit(config, HttpClientFactory.createOkHttpClient(config))
        repository = RealTripRepository(retrofit.create(TripApiService::class.java), isDriverSession = { true })
    }
    @After fun tearDown() { server.shutdown() }

    private fun snapshot(state: String = "IN_PROGRESS", version: Int = 5, payment: String = "AUTHORIZED") = """
        {"tripId":"$tripId","state":"$state","statusVersion":$version,
         "pickup":{"latitude":10.0,"longitude":106.0},"dropoff":{"latitude":11.0,"longitude":106.0},
         "fare":{"amountMinor":10000,"currency":"VND","priceVersion":"v1","frozenAt":"2026-10-26T00:00:00Z"},
         "matchingRound":2,"assignedDriverId":"driver-1","reservationId":"$reservation",
         "isPaymentAuthorized":true,"paymentStatus":"$payment",
         "createdAt":"2026-10-26T00:00:00Z","lastUpdatedAt":"2026-10-26T00:00:00Z"}
    """.trimIndent()
    private fun respond(body: String, code: Int = 200) {
        server.enqueue(MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body))
    }

    @Test fun startTrip_consumesSafePickupPreconditionWithoutSendingClientVerification() = runTest {
        respond(snapshot("READY_TO_START"))
        respond("""{"code":"PICKUP_VERIFICATION_REQUIRED","message":"Pickup verification required","retryDirective":"DO_NOT_RETRY"}""", 412)
        val result = repository.startTrip(tripId, 5, "driver-1", reservation, "untrusted-client-challenge")
        assertTrue((result.exceptionOrNull() as AppErrorException).error is AppError.Validation)
        assertEquals("/driver/rides/$tripId", server.takeRequest().path)
        val command = server.takeRequest()
        assertEquals("/driver/rides/$tripId/start", command.path)
        val body = command.body.readUtf8()
        assertTrue(body.contains("\"operationId\""))
        assertTrue(body.contains("\"matchingRound\":2"))
        assertFalse(body.contains("driverId"))
        assertFalse(body.contains("pickup"))
    }

    @Test fun completeTrip_reusesLogicalOperationAfterUnknownAndMapsPendingCapture() = runTest {
        respond(snapshot())
        respond("""{"code":"UNKNOWN_OUTCOME","message":"Refetch Trip","retryDirective":"RECONCILE_EXISTING"}""", 503)
        val first = repository.completeTrip(tripId, 5, "driver-1", reservation)
        assertTrue((first.exceptionOrNull() as AppErrorException).error is AppError.UnknownOutcome)
        server.takeRequest()
        val originalBody = server.takeRequest().body.readUtf8()
        respond(snapshot())
        respond(snapshot("COMPLETED", 6, "CAPTURE_PENDING"))
        val result = repository.completeTrip(tripId, 5, "driver-1", reservation).getOrThrow()
        server.takeRequest()
        assertEquals(originalBody, server.takeRequest().body.readUtf8())
        assertEquals("COMPLETED", result.state)
        assertEquals(PaymentReceiptState.PendingCapture, result.paymentReceiptState)
        assertFalse(result.paymentReceiptState.isSettled)
    }

    @Test fun driverReads_useDriverScopeAndKeepPaymentReviewSeparateFromCompletion() = runTest {
        respond(snapshot("COMPLETED", 6, "REQUIRES_REVIEW"))
        val result = repository.getTripById(tripId).getOrThrow()!!
        assertEquals("/driver/rides/$tripId", server.takeRequest().path)
        assertTrue(result.paymentReceiptState is PaymentReceiptState.PendingReview)
        assertFalse(result.paymentReceiptState.isSettled)
        respond(snapshot("COMPLETED", 6, "CAPTURED"))
        assertTrue(repository.getDriverTripById(tripId).getOrThrow()!!.paymentReceiptState.isSettled)
    }

    @Test fun completeTrip_rejectsSupersededAssignmentBeforeDispatch() = runTest {
        respond(snapshot().replace(reservation, "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb"))
        val result = repository.completeTrip(tripId, 5, "driver-1", reservation)
        assertTrue((result.exceptionOrNull() as AppErrorException).error is AppError.Conflict)
        assertEquals(1, server.requestCount)
    }

    @Test fun missingPaymentEvidence_staysUnavailableForCompletedTrip() = runTest {
        respond(snapshot("COMPLETED", 6, "unknown-future-status"))
        assertEquals(PaymentReceiptState.Unavailable, repository.getDriverTripById(tripId).getOrThrow()!!.paymentReceiptState)
    }

    @Test fun completeTrip_reconcilesAnAlreadyCompletedServerSnapshotWithoutAnotherMutation() = runTest {
        respond(snapshot("COMPLETED", 6, "CAPTURE_PENDING"))
        val result = repository.completeTrip(tripId, 5, "driver-1", reservation).getOrThrow()
        assertEquals("COMPLETED", result.state)
        assertFalse(result.paymentReceiptState.isSettled)
        assertEquals(1, server.requestCount)
        assertEquals("GET", server.takeRequest().method)
    }

    @Test
    fun reportUnableToPickup_postsExactAssignmentAndReturnsRecoveringSnapshot() = runTest {
        respond(snapshot("READY_TO_START", 5))
        respond(snapshot("RECOVERING", 6))

        val result = repository.reportUnableToPickup(tripId, 5, "driver-1", reservation, 2).getOrThrow()

        assertEquals("RECOVERING", result.state)
        assertEquals(2, server.requestCount)
        val read = server.takeRequest()
        val post = server.takeRequest()
        assertEquals(listOf("GET", "POST"), listOf(read.method, post.method))
        assertEquals(listOf("/driver/rides/$tripId", "/rides/$tripId/unable-to-pickup"),
            listOf(read.path, post.path))
        val body = post.body.readUtf8()
        assertTrue(body.contains("\"reservationId\":\"$reservation\""))
        assertTrue(body.contains("\"matchingRound\":2"))
        assertTrue(body.contains("\"expectedVersion\":5"))
    }

    @Test
    fun reportUnableToPickup_rejectsSupersededAssignmentBeforeDispatch() = runTest {
        respond(snapshot("READY_TO_START", 5).replace(reservation, "cccccccc-cccc-cccc-cccc-cccccccccccc"))

        val result = repository.reportUnableToPickup(tripId, 5, "driver-1", reservation, 2)

        assertTrue((result.exceptionOrNull() as AppErrorException).error is AppError.Conflict)
        assertEquals(1, server.requestCount)
    }
}
