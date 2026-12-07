package dev.ridehailing.mobile.presentation.toi

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendClient
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendRequest
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendResponse
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendSession
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fake-HTTP proofs for the Trip parity slice: DriverHome offer/assignment
 * transition, commercial create-ride fields, backend fare, arrival, rating,
 * receipt, history and earnings. No socket is opened and no token is printed.
 */
class ToiParityApisTest {
    private val pickup = GeoPoint(latitude = 21.0285, longitude = 105.8538)
    private val dropoff = GeoPoint(latitude = 21.0313, longitude = 105.8128)

    @Test
    fun `driver home opens a CURRENT offer`() = runBlocking {
        val transport = FakeTransport { request ->
            when {
                request.url.endsWith("/driver/rides/active") -> notFoundActive()
                request.url.endsWith("/driver-offers/current") ->
                    ToiBackendResponse(200, OFFER_REPLY_FIXTURE)
                else -> ToiBackendResponse(404, ERROR_FIXTURE)
            }
        }
        val state = backendState(transport)
        state.seedScreen(ToiDemoScreen.DriverHome)

        state.refreshBackendTrip()

        assertEquals(ToiDemoScreen.DriverOffer, state.screen)
        assertEquals(ToiRole.Driver, state.role)
        val offer = state.backendOffer
        assertNotNull(offer)
        assertEquals(TRIP_ID, offer!!.tripId)
        assertEquals("Có chuyến mới", state.backendStatus)
    }

    @Test
    fun `reserved active trip with a CURRENT offer opens DriverOffer`() = runBlocking {
        val transport = FakeTransport { request ->
            when {
                request.url.endsWith("/driver/rides/active") ->
                    ToiBackendResponse(200, activeTrip("DRIVER_RESERVED"))
                request.url.endsWith("/driver-offers/current") ->
                    ToiBackendResponse(200, OFFER_REPLY_FIXTURE)
                else -> ToiBackendResponse(404, ERROR_FIXTURE)
            }
        }
        val state = backendState(transport)
        state.seedScreen(ToiDemoScreen.DriverHome)

        state.refreshBackendTrip()
        awaitUntil { state.screen == ToiDemoScreen.DriverOffer }

        assertEquals(ToiDemoScreen.DriverOffer, state.screen)
        assertEquals(ToiRole.Driver, state.role)
        assertEquals(TRIP_ID, state.backendOffer?.tripId)
        assertEquals("Có chuyến mới", state.backendStatus)
    }

    @Test
    fun `current offer hydrates pickup dropoff fare tier and payment from the driver snapshot`() =
        runBlocking {
            val transport = FakeTransport { request ->
                when {
                    request.url.endsWith("/driver/rides/active") ->
                        ToiBackendResponse(200, activeTrip("DRIVER_RESERVED"))
                    request.url.endsWith("/driver/rides/$TRIP_ID") ->
                        ToiBackendResponse(200, activeTrip("DRIVER_RESERVED"))
                    request.url.endsWith("/driver-offers/current") ->
                        ToiBackendResponse(200, OFFER_REPLY_FIXTURE)
                    else -> ToiBackendResponse(404, ERROR_FIXTURE)
                }
            }
            val state = backendState(transport)
            state.seedScreen(ToiDemoScreen.DriverHome)

            state.refreshBackendTrip()
            awaitUntil {
                state.screen == ToiDemoScreen.DriverOffer &&
                    state.backendTrip?.tripId == TRIP_ID
            }

            assertEquals("Hồ Hoàn Kiếm, Quận Hoàn Kiếm", state.driverPickupLabel)
            assertEquals("Lotte Center, Quận Ba Đình", state.driverDropoffLabel)
            assertEquals(64_000L, state.fareAmount)
            assertEquals(formatVnd(64_000L), state.fareLabel)
            assertEquals("Xe lớn", state.driverServiceTitle)
            assertEquals("Ví TỚI", state.driverPaymentLabel)
            val snapshotRequest = transport.requests.first {
                it.url.endsWith("/driver/rides/$TRIP_ID")
            }
            assertEquals("GET", snapshotRequest.method)
            assertEquals("Bearer driver-jwt", snapshotRequest.headers["Authorization"])
            assertFalse(state.driverPickupLabel.contains("21.0285"))
        }

    /**
     * Regression: a re-poll of the offer that is already hydrated must keep the
     * server fare.
     *
     * The poll used to clear `backendFare` unconditionally and then call
     * `hydrateOfferSnapshot`, which correctly early-returns for the snapshot it
     * already applied. The fare was therefore never restored, `fareAmount` /
     * `fareLabel` fell back to the local demo fare, and the value a Driver saw
     * depended on which poll tick the screen read — the intermittent
     * 64,000-vs-local-fare parity failure.
     *
     * The active-ride endpoint is a 404 here on purpose, so the offer path is the
     * only writer of `backendFare` and the assertion cannot be satisfied by an
     * unrelated snapshot re-apply.
     */
    @Test
    fun `re-polling a still-current offer keeps the server fare`() = runBlocking {
        val transport = FakeTransport { request ->
            when {
                request.url.endsWith("/driver/rides/active") -> notFoundActive()
                request.url.endsWith("/driver/rides/$TRIP_ID") ->
                    ToiBackendResponse(200, activeTrip("DRIVER_RESERVED"))
                request.url.endsWith("/driver-offers/current") ->
                    ToiBackendResponse(200, OFFER_REPLY_FIXTURE)
                else -> ToiBackendResponse(404, ERROR_FIXTURE)
            }
        }
        val state = backendState(transport)
        state.seedScreen(ToiDemoScreen.DriverHome)

        // First poll hydrates the offer snapshot and its authoritative fare.
        state.refreshBackendTrip()
        awaitUntil { state.backendTrip?.tripId == TRIP_ID }
        assertEquals(64_000L, state.backendFare?.amountMinor)

        // Same offer identity, second poll. The hydrate is a no-op here, so the
        // fare must survive it intact.
        state.seedScreen(ToiDemoScreen.DriverHome)
        state.refreshBackendTrip()

        assertEquals(TRIP_ID, state.backendTrip?.tripId)
        assertEquals(64_000L, state.backendFare?.amountMinor)
        assertEquals(64_000L, state.fareAmount)
        assertEquals(formatVnd(64_000L), state.fareLabel)
    }

    @Test
    fun `reserved active trip does not clear the current offer on the offer screen`() = runBlocking {
        val transport = FakeTransport { request ->
            when {
                request.url.endsWith("/driver/rides/active") ->
                    ToiBackendResponse(200, activeTrip("DRIVER_RESERVED"))
                request.url.endsWith("/driver-offers/current") ->
                    ToiBackendResponse(200, OFFER_REPLY_FIXTURE)
                else -> ToiBackendResponse(404, ERROR_FIXTURE)
            }
        }
        val state = backendState(transport)
        state.seedScreen(ToiDemoScreen.DriverOffer)

        state.refreshBackendTrip()
        awaitUntil { state.backendOffer != null }

        assertEquals(ToiDemoScreen.DriverOffer, state.screen)
        assertEquals(TRIP_ID, state.backendOffer?.tripId)
    }

    @Test
    fun `driver home follows an assigned active ride to pickup`() = runBlocking {
        val transport = FakeTransport { request ->
            when {
                request.url.endsWith("/driver/rides/active") ->
                    ToiBackendResponse(200, activeTrip("DRIVER_ACCEPTED"))
                request.url.contains("/driver-offers/current") ->
                    ToiBackendResponse(200, NONE_OFFER_FIXTURE)
                else -> ToiBackendResponse(404, ERROR_FIXTURE)
            }
        }
        val state = backendState(transport)
        state.seedScreen(ToiDemoScreen.DriverHome)

        state.refreshBackendTrip()

        assertEquals(ToiDemoScreen.DriverPickup, state.screen)
        assertEquals(ToiTripStage.DriverAssigned, state.tripStage)
        assertEquals(TRIP_ID, state.backendTripId)
        assertEquals(64_000L, state.fareAmount)
        assertEquals(formatVnd(64_000L), state.fareLabel)
    }

    @Test
    fun `driver home follows an in-progress active ride to in-trip`() = runBlocking {
        val transport = FakeTransport { request ->
            when {
                request.url.endsWith("/driver/rides/active") ->
                    ToiBackendResponse(200, activeTrip("IN_PROGRESS"))
                else -> ToiBackendResponse(200, NONE_OFFER_FIXTURE)
            }
        }
        val state = backendState(transport)
        state.seedScreen(ToiDemoScreen.DriverHome)

        state.refreshBackendTrip()

        assertEquals(ToiDemoScreen.DriverInTrip, state.screen)
        assertEquals(ToiTripStage.InTrip, state.tripStage)
    }

    @Test
    fun `expired offer keeps the driver home`() = runBlocking {
        val transport = FakeTransport { request ->
            when {
                request.url.endsWith("/driver/rides/active") -> notFoundActive()
                else -> ToiBackendResponse(200, EXPIRED_OFFER_FIXTURE)
            }
        }
        val state = backendState(transport)
        state.seedScreen(ToiDemoScreen.DriverHome)

        state.refreshBackendTrip()

        assertEquals(ToiDemoScreen.DriverHome, state.screen)
        assertNull(state.backendOffer)
        assertEquals("Chuyến mời đã hết hạn", state.backendStatus)
    }

    @Test
    fun `create ride sends the selected tier and payment method`() = runBlocking {
        val transport = FakeTransport { ToiBackendResponse(200, activeTrip("MATCHING")) }
        val client = client(transport)

        client.createRide(pickup, dropoff, "idem-1", "LARGE_CAR", "WALLET").getOrThrow()

        val request = transport.requests.single()
        assertEquals("POST", request.method)
        assertEquals("http://10.0.2.2:8080/rides", request.url)
        assertEquals("Bearer rider-jwt", request.headers["Authorization"])
        assertTrue(request.body.orEmpty().contains("\"serviceTier\":\"LARGE_CAR\""))
        assertTrue(request.body.orEmpty().contains("\"paymentMethod\":\"WALLET\""))
        assertFalse(request.toString().contains("rider-jwt"))
    }

    @Test
    fun `backend fare overrides the local fare on poll`() = runBlocking {
        val transport = FakeTransport { ToiBackendResponse(200, activeTrip("DRIVER_ACCEPTED")) }
        val state = backendState(transport)
        state.seedScreen(ToiDemoScreen.ActiveTrip)

        state.refreshBackendTrip()

        assertEquals(64_000L, state.backendFare?.amountMinor)
        assertEquals(64_000L, state.fareAmount)
        assertEquals(formatVnd(64_000L), state.fareLabel)
    }

    @Test
    fun `arrived posts the authoritative command and advances the stage`() = runBlocking {
        val transport = FakeTransport { request ->
            when {
                request.url.endsWith("/driver/rides/active") ->
                    ToiBackendResponse(200, activeTrip("DRIVER_ACCEPTED"))
                request.url.contains("/arrived") ->
                    ToiBackendResponse(200, activeTrip("DRIVER_ARRIVED"))
                else -> ToiBackendResponse(404, ERROR_FIXTURE)
            }
        }
        val state = backendState(transport)
        state.seedScreen(ToiDemoScreen.DriverPickup)
        state.refreshBackendTrip()
        assertEquals(ToiTripStage.DriverAssigned, state.tripStage)

        state.arrivePickup()
        awaitUntil { state.backendTrip?.state == "DRIVER_ARRIVED" }

        assertEquals(ToiTripStage.ArrivedPickup, state.tripStage)
        val arrived = transport.requests.first { it.url.contains("/arrived") }
        assertEquals("POST", arrived.method)
        assertEquals("http://10.0.2.2:8080/driver/rides/$TRIP_ID/arrived", arrived.url)
        assertEquals("Bearer driver-jwt", arrived.headers["Authorization"])
    }

    @Test
    fun `rating is posted once per completed trip`() = runBlocking {
        val transport = FakeTransport { request ->
            when {
                request.url.endsWith("/driver/rides/active") ->
                    ToiBackendResponse(200, activeTrip("COMPLETED"))
                request.url.endsWith(":8080/rides/active") ->
                    ToiBackendResponse(200, activeTrip("COMPLETED"))
                request.url.endsWith("/rides/$TRIP_ID/rating") ->
                    ToiBackendResponse(201, RATING_FIXTURE)
                request.url.endsWith("/rides/$TRIP_ID/receipt") ->
                    ToiBackendResponse(200, RECEIPT_FIXTURE)
                else -> ToiBackendResponse(404, ERROR_FIXTURE)
            }
        }
        val state = backendState(transport)
        state.seedScreen(ToiDemoScreen.ActiveTrip)
        state.refreshBackendTrip()
        assertEquals("COMPLETED", state.backendTrip?.state)

        state.submitTripFeedback(rating = 5, tip = 10_000L)
        awaitUntil { state.isCurrentTripRated }
        state.submitTripFeedback(rating = 5, tip = 10_000L)
        delay(80)

        val ratings = transport.requests.filter { it.url.endsWith("/rating") }
        assertEquals(1, ratings.size)
        val body = ratings.single().body.orEmpty()
        assertTrue(body.contains("\"stars\":5"))
        assertTrue(body.contains("\"tipMinor\":10000"))
        assertEquals("Bearer rider-jwt", ratings.single().headers["Authorization"])
    }

    @Test
    fun `receipt is terminal only and exposes the authoritative total`() = runBlocking {
        val transport = FakeTransport { request ->
            when {
                request.url.endsWith("/driver/rides/active") ->
                    ToiBackendResponse(200, activeTrip("COMPLETED"))
                request.url.endsWith(":8080/rides/active") ->
                    ToiBackendResponse(200, activeTrip("COMPLETED"))
                request.url.endsWith("/rides/$TRIP_ID/receipt") ->
                    ToiBackendResponse(200, RECEIPT_FIXTURE)
                else -> ToiBackendResponse(404, ERROR_FIXTURE)
            }
        }
        val state = backendState(transport)
        state.seedScreen(ToiDemoScreen.ActiveTrip)
        state.refreshBackendTrip()

        state.refreshReceipt()

        assertEquals(ToiReceiptState.Ready, state.receiptState)
        assertTrue(state.canShowReceipt)
        assertEquals(74_000L, state.receiptTotalAmount)
        assertEquals(formatVnd(74_000L), state.receiptTotalLabel)
        assertEquals(64_000L, state.fareAmount)
        assertEquals(5, state.lastRating)
        assertEquals(10_000L, state.lastTip)
    }

    @Test
    fun `receipt is skipped while the trip is active`() = runBlocking {
        val transport = FakeTransport { ToiBackendResponse(200, activeTrip("IN_PROGRESS")) }
        val state = backendState(transport)
        state.seedScreen(ToiDemoScreen.ActiveTrip)
        state.refreshBackendTrip()

        state.refreshReceipt()

        assertEquals(ToiReceiptState.Idle, state.receiptState)
        assertFalse(state.canShowReceipt)
        assertTrue(transport.requests.none { it.url.endsWith("/receipt") })
    }

    @Test
    fun `history loads backend records and keeps the cursor`() = runBlocking {
        val transport = FakeTransport { request ->
            if (request.url.contains("/rides?limit=20")) {
                ToiBackendResponse(200, HISTORY_FIXTURE)
            } else {
                ToiBackendResponse(404, ERROR_FIXTURE)
            }
        }
        val state = backendState(transport)

        state.refreshHistory()

        assertEquals(ToiHistoryState.Ready, state.historyState)
        assertEquals(1, state.history.size)
        val record = state.history.single()
        assertEquals(64_000L, record.fare)
        assertEquals("Xe lớn", record.serviceTitle)
        assertEquals("Ví TỚI", record.paymentMethod)
        assertTrue(record.completed)
        assertEquals("next-page", state.historyNextCursor)
        assertEquals("Bearer rider-jwt", transport.requests.single().headers["Authorization"])
    }

    @Test
    fun `history failure keeps the local records`() = runBlocking {
        val transport = FakeTransport { ToiBackendResponse(500, ERROR_FIXTURE) }
        val state = backendState(transport)
        val localCount = state.history.size
        val firstFare = state.history.first().fare

        state.refreshHistory()

        assertEquals(ToiHistoryState.Fallback, state.historyState)
        assertEquals(localCount, state.history.size)
        assertEquals(firstFare, state.history.first().fare)
    }

    @Test
    fun `earnings summary and daily map into the driver home`() = runBlocking {
        val transport = FakeTransport { request ->
            when {
                request.url.contains("/driver/earnings/summary") ->
                    ToiBackendResponse(200, EARNINGS_SUMMARY_FIXTURE)
                request.url.contains("/driver/earnings/daily") ->
                    ToiBackendResponse(200, EARNINGS_DAILY_FIXTURE)
                else -> ToiBackendResponse(404, ERROR_FIXTURE)
            }
        }
        val state = backendState(transport)

        state.refreshDriverEarnings(1)

        assertEquals(ToiEarningsState.Ready, state.earningsState)
        assertEquals(1, state.earningsDays)
        assertEquals(512_000L, state.driverIncomeToday)
        assertEquals(7, state.driverTripsToday)
        assertEquals(512_000L, state.earningsSummary?.totalMinor)
        assertEquals("2026-11-27", state.earningsDaily?.days?.first()?.date)
        val bar = toiEarningsBars(state.earningsDaily!!.days).single()
        assertEquals("27", bar.first)
        assertEquals(1f, bar.second)
        assertTrue(transport.requests.all { it.headers["Authorization"] == "Bearer driver-jwt" })
    }

    private fun activeTrip(state: String): String = """
        {
          "tripId": "$TRIP_ID",
          "state": "$state",
          "statusVersion": 5,
          "pickup": { "latitude": 21.0285, "longitude": 105.8538 },
          "dropoff": { "latitude": 21.0313, "longitude": 105.8128 },
          "fare": { "amountMinor": 64000, "currency": "VND", "priceVersion": "p0-v1-large-car" },
          "matchingRound": 1,
          "assignedDriverId": "driver-a",
          "reservationId": "$RESERVATION_ID",
          "isPaymentAuthorized": true,
          "serviceTier": "LARGE_CAR",
          "paymentMethod": "WALLET",
          "createdAt": "2026-11-27T09:00:00Z",
          "lastUpdatedAt": "2026-11-27T09:05:00Z"
        }
    """.trimIndent()

    private fun notFoundActive(): ToiBackendResponse = ToiBackendResponse(
        404,
        """{"code":"ACTIVE_TRIP_NOT_FOUND","message":"none","retryDirective":"DO_NOT_RETRY"}""",
    )

    private suspend fun awaitUntil(
        timeoutMillis: Long = 3_000,
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (!condition() && System.currentTimeMillis() < deadline) {
            delay(10)
        }
        assertTrue("condition not met within $timeoutMillis ms", condition())
    }

    private fun client(transport: ToiBackendTransport): ToiBackendClient =
        ToiBackendClient(session = session(), transport = transport)

    private fun backendState(transport: ToiBackendTransport): ToiDemoState =
        ToiDemoState(backendSession = session(), backendClient = client(transport))

    private fun session(): ToiBackendSession = ToiBackendSession(
        gateway = "http://10.0.2.2:8080",
        riderToken = "rider-jwt",
        driverToken = "driver-jwt",
        driverId = "driver-a",
        driverSessionEpoch = 1L,
        driverSessionId = "session-a",
    )

    private class FakeTransport(
        private val responder: (ToiBackendRequest) -> ToiBackendResponse,
    ) : ToiBackendTransport {
        val requests = mutableListOf<ToiBackendRequest>()

        override fun execute(request: ToiBackendRequest): ToiBackendResponse {
            synchronized(requests) { requests += request }
            return responder(request)
        }
    }

    private companion object {
        const val TRIP_ID = "11111111-1111-1111-1111-111111111111"
        const val RESERVATION_ID = "22222222-2222-2222-2222-222222222222"

        val OFFER_REPLY_FIXTURE = """
            {
              "outcome": "CURRENT",
              "offer": {
                "tripId": "$TRIP_ID",
                "reservationId": "$RESERVATION_ID",
                "matchingRound": 1,
                "driverVersion": 3,
                "correlationId": "correlation-1",
                "expiresAt": "2026-11-27T10:00:30Z",
                "state": "CURRENT"
              },
              "serverTime": "2026-11-27T10:00:00Z"
            }
        """.trimIndent()

        val NONE_OFFER_FIXTURE = """
            { "outcome": "NONE", "offer": null, "serverTime": "2026-11-27T10:00:00Z" }
        """.trimIndent()

        val EXPIRED_OFFER_FIXTURE = """
            {
              "outcome": "EXPIRED",
              "offer": {
                "tripId": "$TRIP_ID",
                "reservationId": "$RESERVATION_ID",
                "matchingRound": 1,
                "driverVersion": 3,
                "correlationId": "correlation-1",
                "expiresAt": "2026-11-27T09:59:00Z",
                "state": "EXPIRED"
              },
              "serverTime": "2026-11-27T10:00:00Z"
            }
        """.trimIndent()

        val RATING_FIXTURE = """
            {
              "tripId": "$TRIP_ID",
              "stars": 5,
              "tipMinor": 10000,
              "driverId": "driver-a",
              "createdAt": "2026-11-27T09:06:00Z"
            }
        """.trimIndent()

        val RECEIPT_FIXTURE = """
            {
              "tripId": "$TRIP_ID",
              "state": "COMPLETED",
              "serviceTier": "LARGE_CAR",
              "paymentMethod": "WALLET",
              "pickup": { "latitude": 21.0285, "longitude": 105.8538 },
              "dropoff": { "latitude": 21.0313, "longitude": 105.8128 },
              "distanceKm": 4.3,
              "fare": {
                "fareMinor": 64000,
                "tipMinor": 10000,
                "discountMinor": 0,
                "totalMinor": 74000,
                "chargedMinor": 74000,
                "currency": "VND"
              },
              "payment": { "method": "WALLET", "authorized": true, "status": "CAPTURED" },
              "driverId": "driver-a",
              "requestedAt": "2026-11-27T09:00:00Z",
              "arrivedAt": "2026-11-27T09:03:00Z",
              "completedAt": "2026-11-27T09:05:00Z",
              "rating": {
                "tripId": "$TRIP_ID",
                "stars": 5,
                "tipMinor": 10000,
                "driverId": "driver-a",
                "createdAt": "2026-11-27T09:06:00Z"
              }
            }
        """.trimIndent()

        val HISTORY_FIXTURE = """
            {
              "items": [
                {
                  "tripId": "$TRIP_ID",
                  "state": "COMPLETED",
                  "statusVersion": 9,
                  "serviceTier": "LARGE_CAR",
                  "paymentMethod": "WALLET",
                  "pickup": { "latitude": 21.0285, "longitude": 105.8538 },
                  "dropoff": { "latitude": 21.0313, "longitude": 105.8128 },
                  "fare": { "amountMinor": 64000, "currency": "VND", "priceVersion": "p0-v1-large-car" },
                  "createdAt": "2026-11-27T09:00:00Z",
                  "lastUpdatedAt": "2026-11-27T09:05:00Z",
                  "completedAt": "2026-11-27T09:05:00Z"
                }
              ],
              "nextCursor": "next-page"
            }
        """.trimIndent()

        val EARNINGS_SUMMARY_FIXTURE = """
            {
              "driverId": "driver-a",
              "currency": "VND",
              "from": "2026-11-26T00:00:00Z",
              "to": "2026-11-27T00:00:00Z",
              "completedTrips": 7,
              "paymentAuthorizedTrips": 7,
              "capturedTrips": 5,
              "grossFareMinor": 450000,
              "tipsMinor": 62000,
              "totalMinor": 512000,
              "byServiceTier": [
                { "serviceTier": "LARGE_CAR", "trips": 7, "grossFareMinor": 450000,
                  "tipsMinor": 62000, "totalMinor": 512000 }
              ]
            }
        """.trimIndent()

        val EARNINGS_DAILY_FIXTURE = """
            {
              "driverId": "driver-a",
              "currency": "VND",
              "from": "2026-11-26T00:00:00Z",
              "to": "2026-11-27T00:00:00Z",
              "days": [
                { "date": "2026-11-27", "trips": 7, "paymentAuthorizedTrips": 7,
                  "capturedTrips": 5, "grossFareMinor": 450000, "tipsMinor": 62000,
                  "totalMinor": 512000 }
              ]
            }
        """.trimIndent()

        val ERROR_FIXTURE = """
            {
              "code": "DEPENDENCY_UNAVAILABLE",
              "message": "unavailable",
              "retryDirective": "RETRY_WITH_BACKOFF",
              "correlationId": "test-correlation"
            }
        """.trimIndent()
    }
}
