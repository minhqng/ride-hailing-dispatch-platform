package dev.ridehailing.mobile.data.trip

import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.remote.api.TripApiService
import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import dev.ridehailing.mobile.domain.trip.PickupVerificationError
import dev.ridehailing.mobile.domain.trip.PickupVerificationException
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
 * Repository proofs for the Driver Pickup PIN verify command
 * (`POST /driver/rides/{tripId}/pickup/verify`) against a real HTTP stack.
 * Scripted bodies mirror `PickupChallengeEndpoints.cs` verbatim.
 */
class RealTripRepositoryPickupVerificationTest {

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
        val retrofit = HttpClientFactory.createRetrofit(
            config,
            HttpClientFactory.createOkHttpClient(config)
        )
        return RealTripRepository(retrofit.create(TripApiService::class.java))
    }

    private fun tripBody(
        statusVersion: Long = 10,
        pickupChallengeId: String? = "challenge-1",
        pickupVerificationState: String? = "ACTIVE"
    ): String {
        val challenge = pickupChallengeId?.let { "\"pickupChallengeId\":\"$it\"," } ?: ""
        val verification = pickupVerificationState?.let {
            "\"pickupVerificationState\":\"$it\","
        } ?: ""
        return """
            {
              "tripId": "trip-1",
              "state": "READY_TO_START",
              "statusVersion": $statusVersion,
              "pickup": {"latitude": 10.772, "longitude": 106.698},
              "dropoff": {"latitude": 10.818, "longitude": 106.652},
              "fare": {"amountMinor": 185000, "currency": "VND", "priceVersion": "v1", "frozenAt": "2026-10-05T09:00:00Z"},
              "matchingRound": 1,
              "assignedDriverId": "driver-1",
              "reservationId": "reservation-1",
              "isPaymentAuthorized": true,
              $challenge
              $verification
              "createdAt": "2026-10-05T09:00:00Z",
              "lastUpdatedAt": "2026-10-05T09:01:00Z"
            }
        """.trimIndent()
    }

    private fun verifyOk(): String =
        """{"verified":true,"challengeId":"challenge-1","state":"VERIFIED"}"""

    private fun failure(result: Result<*>): PickupVerificationException {
        val exception = result.exceptionOrNull()
        assertTrue("Expected typed failure, got $result", exception is PickupVerificationException)
        return exception as PickupVerificationException
    }

    @Test
    fun `success posts challenge and pin then returns the canonical verified snapshot`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(tripBody()))
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(verifyOk())
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                tripBody(
                    statusVersion = 11,
                    pickupVerificationState = "VERIFIED"
                )
            )
        )

        val result = repository().verifyPickup(
            tripId = "trip-1",
            reservationId = "reservation-1",
            pickupChallengeId = "challenge-1",
            pin = "123456"
        )

        val snapshot = result.getOrThrow()
        assertEquals(11L, snapshot.statusVersion)
        assertEquals("VERIFIED", snapshot.pickupVerificationState)
        assertEquals("challenge-1", snapshot.pickupChallengeId)

        val preRead = server.takeRequest()
        assertEquals("GET", preRead.method)
        assertEquals("/driver/rides/trip-1", preRead.path)
        val verify = server.takeRequest()
        assertEquals("POST", verify.method)
        assertEquals("/driver/rides/trip-1/pickup/verify", verify.path)
        val body = verify.body.readUtf8()
        assertTrue(body.contains("\"challengeId\":\"challenge-1\""))
        assertTrue(body.contains("\"pin\":\"123456\""))
        assertFalse("Driver identity is never client-supplied", body.contains("driver-1"))
        assertEquals("GET", server.takeRequest().method)
    }

    @Test
    fun `wrong pin maps to typed invalid with remaining attempts and never reads again`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(tripBody()))
        server.enqueue(
            MockResponse().setResponseCode(400)
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """{"code":"PICKUP_PIN_INVALID","message":"The pickup PIN is incorrect.",
                       "retryDirective":"RETRY_SAME_COMMAND","remainingAttempts":2,
                       "resourceId":"trip-1"}"""
                )
        )

        val error = failure(
            repository().verifyPickup("trip-1", "reservation-1", "challenge-1", "000000")
        )

        assertEquals(PickupVerificationError.InvalidPin(2), error.reason)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `locked maps to typed locked with retry-after`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(tripBody()))
        server.enqueue(
            MockResponse().setResponseCode(423)
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """{"code":"PICKUP_PIN_LOCKED","message":"Locked",
                       "retryDirective":"REFRESH_RESOURCE","retryAfterSeconds":30}"""
                )
        )

        val error = failure(
            repository().verifyPickup("trip-1", "reservation-1", "challenge-1", "000000")
        )

        assertEquals(PickupVerificationError.Locked(30), error.reason)
    }

    @Test
    fun `expired challenge maps to typed expired`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(tripBody()))
        server.enqueue(
            MockResponse().setResponseCode(410)
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """{"code":"PICKUP_CHALLENGE_EXPIRED","message":"Expired",
                       "retryDirective":"REFRESH_RESOURCE","resourceId":"trip-1"}"""
                )
        )

        val error = failure(
            repository().verifyPickup("trip-1", "reservation-1", "challenge-1", "123456")
        )

        assertEquals(PickupVerificationError.Expired, error.reason)
    }

    @Test
    fun `stale local reservation fails closed before posting`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(tripBody()))

        val error = failure(
            repository().verifyPickup("trip-1", "other-reservation", "challenge-1", "123456")
        )

        assertTrue(error.reason is PickupVerificationError.StaleAssignment)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `already-verified current challenge replays without a second mutation`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                tripBody(pickupVerificationState = "VERIFIED")
            )
        )

        val snapshot = repository().verifyPickup(
            "trip-1", "reservation-1", "challenge-1", "123456"
        ).getOrThrow()

        assertEquals("VERIFIED", snapshot.pickupVerificationState)
        assertEquals(1, server.requestCount)
    }
}
