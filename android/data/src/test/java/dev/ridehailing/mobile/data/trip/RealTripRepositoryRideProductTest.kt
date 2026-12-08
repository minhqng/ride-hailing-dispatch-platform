package dev.ridehailing.mobile.data.trip

import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.remote.api.TripApiService
import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.trip.PaymentReceiptState
import dev.ridehailing.mobile.domain.map.GeoPoint
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * HTTP proofs for the Rider product-parity surface and commercial CreateRide
 * against the production Retrofit/OkHttp stack.
 */
class RealTripRepositoryRideProductTest {

    private lateinit var server: MockWebServer
    private val json = Json { ignoreUnknownKeys = true }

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
            readTimeoutSeconds = 5,
            writeTimeoutSeconds = 5
        )
        val client = HttpClientFactory.createOkHttpClient(config)
        return RealTripRepository(HttpClientFactory.createRetrofit(config, client).create(TripApiService::class.java))
    }

    private fun historyItem(tripId: String = "trip-1", state: String = "COMPLETED"): String = """
        {
          "tripId": "$tripId",
          "state": "$state",
          "statusVersion": 7,
          "serviceTier": "CAR",
          "paymentMethod": "CARD",
          "pickup": {"latitude": 10.772, "longitude": 106.698},
          "dropoff": {"latitude": 10.818, "longitude": 106.652},
          "fare": {"amountMinor": 152000, "currency": "VND", "priceVersion": "p0-v1-car", "frozenAt": "2026-11-27T08:00:00Z"},
          "createdAt": "2026-11-27T08:00:00Z",
          "lastUpdatedAt": "2026-11-27T08:10:00Z",
          "arrivedAt": "2026-11-27T08:02:00Z",
          "completedAt": "2026-11-27T08:10:00Z"
        }
    """.trimIndent()

    private fun receiptBody(): String = """
        {
          "tripId": "trip-1",
          "state": "COMPLETED",
          "serviceTier": "CAR",
          "paymentMethod": "CARD",
          "pickup": {"latitude": 10.772, "longitude": 106.698},
          "dropoff": {"latitude": 10.818, "longitude": 106.652},
          "distanceKm": 7.16994,
          "fare": {"fareMinor": 152000, "tipMinor": 10000, "discountMinor": 0, "totalMinor": 162000, "chargedMinor": 162000, "currency": "VND"},
          "payment": {"method": "CARD", "authorized": true, "status": "CAPTURED"},
          "driverId": "driver-a",
          "requestedAt": "2026-11-27T08:00:00Z",
          "arrivedAt": "2026-11-27T08:02:00Z",
          "completedAt": "2026-11-27T08:10:00Z",
          "rating": {"tripId": "trip-1", "stars": 5, "tipMinor": 10000, "driverId": "driver-a", "createdAt": "2026-11-27T08:11:00Z"}
        }
    """.trimIndent()

    private fun errorBody(code: String, directive: String, resourceId: String = "trip-1"): String = """
        {"code":"$code","message":"Server message for $code.","retryDirective":"$directive","resourceId":"$resourceId","correlationId":"corr"}
    """.trimIndent()

    private fun snapshotBody(state: String = "DRIVER_ACCEPTED", version: Long = 5L): String = """
        {
          "tripId": "trip-arrive",
          "state": "$state",
          "statusVersion": $version,
          "pickup": {"latitude": 10.772, "longitude": 106.698},
          "dropoff": {"latitude": 10.818, "longitude": 106.652},
          "fare": {"amountMinor": 101000, "currency": "VND", "priceVersion": "p0-v1", "frozenAt": "2026-11-27T08:00:00Z"},
          "matchingRound": 2,
          "assignedDriverId": "driver-a",
          "reservationId": "res-1",
          "createdAt": "2026-11-27T08:00:00Z",
          "lastUpdatedAt": "2026-11-27T08:01:00Z",
          "arrivedAt": ${if (state == "DRIVER_ARRIVED") "\"2026-11-27T08:02:00Z\"" else "null"}
        }
    """.trimIndent()

    @Test
    fun `history requests limit and cursor and maps service tier facts`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""
            {"items":[${historyItem()}],"nextCursor":"next-1"}
        """.trimIndent()))

        val page = repository().getRideHistory(limit = 20, cursor = null).getOrThrow()

        assertEquals(1, page.items.size)
        assertEquals("next-1", page.nextCursor)
        val item = page.items.single()
        assertEquals("CAR", item.serviceTier)
        assertEquals("CARD", item.paymentMethod)
        assertEquals(152000L, item.fareAmountMinor)
        assertEquals("2026-11-27T08:02:00Z", item.arrivedAt)
        assertEquals("/rides?limit=20", server.takeRequest().path)
    }

    @Test
    fun `history sends the opaque cursor and maps an empty page`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"items":[],"nextCursor":null}"""))

        val page = repository().getRideHistory(limit = 20, cursor = "abc-_").getOrThrow()

        assertTrue(page.items.isEmpty())
        assertNull(page.nextCursor)
        assertEquals("/rides?limit=20&cursor=abc-_", server.takeRequest().path)
    }

    @Test
    fun `history maps server rejection to a typed error`() = runTest {
        server.enqueue(MockResponse().setResponseCode(500).setBody(errorBody("INFRASTRUCTURE_ERROR", "RETRY_SAME_COMMAND")))

        val error = (repository().getRideHistory().exceptionOrNull() as AppErrorException).error

        assertTrue(error is AppError.Transient)
    }

    @Test
    fun `history 404 signals unsupported backend for v1 fallback`() = runTest {
        server.enqueue(MockResponse().setResponseCode(404).setBody(errorBody("ACTIVE_TRIP_NOT_FOUND", "DO_NOT_RETRY")))

        val failure = repository().getRideHistory().exceptionOrNull()

        assertTrue(failure is UnsupportedOperationException)
    }

    @Test
    fun `receipt maps fare tip payment and rating`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(receiptBody()))

        val receipt = repository().getRideReceipt("trip-1").getOrThrow()

        assertEquals(152000L, receipt.fareMinor)
        assertEquals(10000L, receipt.tipMinor)
        assertEquals(162000L, receipt.totalMinor)
        assertEquals("CAPTURED", receipt.paymentStatus)
        assertEquals(7.16994, receipt.distanceKm, 0.00001)
        assertEquals(5, receipt.rating?.stars)
        assertEquals("/rides/trip-1/receipt", server.takeRequest().path)
    }

    @Test
    fun `receipt active-trip conflict stays a typed conflict`() = runTest {
        server.enqueue(MockResponse().setResponseCode(409).setBody(errorBody("RECEIPT_NOT_AVAILABLE", "REFRESH_RESOURCE")))

        val error = (repository().getRideReceipt("trip-1").exceptionOrNull() as AppErrorException).error

        assertTrue(error is AppError.Conflict)
    }

    @Test
    fun `rating posts stars and tip and maps the canonical response`() = runTest {
        server.enqueue(MockResponse().setResponseCode(201).setBody("""
            {"tripId":"trip-1","stars":5,"tipMinor":10000,"driverId":"driver-a","createdAt":"2026-11-27T08:11:00Z"}
        """.trimIndent()))

        val rating = repository().rateRide("trip-1", 5, 10000).getOrThrow()

        assertEquals(5, rating.stars)
        assertEquals(10000L, rating.tipMinor)
        val request = server.takeRequest()
        assertEquals("/rides/trip-1/rating", request.path)
        val body = json.parseToJsonElement(request.body.readUtf8()).jsonObject
        assertEquals("5", body.getValue("stars").jsonPrimitive.content)
        assertEquals("10000", body.getValue("tipMinor").jsonPrimitive.content)
    }

    @Test
    fun `rating conflict is typed and never silently succeeds`() = runTest {
        server.enqueue(MockResponse().setResponseCode(409).setBody(errorBody("RATING_CONFLICT", "DO_NOT_RETRY")))

        val error = (repository().rateRide("trip-1", 4).exceptionOrNull() as AppErrorException).error

        assertTrue(error is AppError.Conflict)
    }

    @Test
    fun `commercial create sends selected tier and payment method`() = runTest {
        server.enqueue(MockResponse().setResponseCode(201).setBody(snapshotBody(state = "MATCHING")))

        val result = repository().createRide(
            GeoPoint(10.772, 106.698),
            GeoPoint(10.818, 106.652),
            "key-tier",
            "LARGE_CAR",
            "WALLET"
        )

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("/rides", request.path)
        val body = json.parseToJsonElement(request.body.readUtf8()).jsonObject
        assertEquals("LARGE_CAR", body.getValue("serviceTier").jsonPrimitive.content)
        assertEquals("WALLET", body.getValue("paymentMethod").jsonPrimitive.content)
    }

    @Test
    fun `arrival reads canonical assignment then posts the arrived command`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(snapshotBody()))
        server.enqueue(MockResponse().setResponseCode(200).setBody(snapshotBody("DRIVER_ARRIVED")))

        val snapshot = repository().arriveAtPickup("trip-arrive", 5L, "driver-a", "res-1").getOrThrow()

        assertEquals("DRIVER_ARRIVED", snapshot.state)
        assertEquals("2026-11-27T08:02:00Z", snapshot.arrivedAt)
        assertEquals("/driver/rides/trip-arrive", server.takeRequest().path)
        val command = server.takeRequest()
        assertEquals("/driver/rides/trip-arrive/arrived", command.path)
        assertEquals("POST", command.method)
        val body = json.parseToJsonElement(command.body.readUtf8()).jsonObject
        assertEquals("res-1", body.getValue("reservationId").jsonPrimitive.content)
        assertEquals("5", body.getValue("expectedVersion").jsonPrimitive.content)
        assertEquals("2", body.getValue("matchingRound").jsonPrimitive.content)
    }

    @Test
    fun `arrival rejects a stale version without issuing the command`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(snapshotBody(version = 6L)))

        val error = (repository().arriveAtPickup("trip-arrive", 5L, "driver-a", "res-1")
            .exceptionOrNull() as AppErrorException).error

        assertTrue(error is AppError.Conflict)
        assertEquals(1, server.requestCount)
    }

    private val cashFact = """
        {"tripId":"trip-arrive","collectedAmountMinor":101000,"currency":"VND",
         "confirmedAt":"2026-11-27T08:11:00Z","confirmedByDriverId":"driver-a"}
    """.trimIndent()

    private fun cashSnapshot(paymentStatus: String, fact: String? = null): String =
        snapshotBody(state = "COMPLETED").dropLast(1) +
            "," + """"paymentMethod":"CASH","paymentStatus":"$paymentStatus","cashCollection":$fact}"""

    @Test
    fun cashConfirmationReadsNestedAttestationAndPostsFrozenFare() = runTest {
        server.enqueue(MockResponse().setBody(cashSnapshot("CASH_PENDING_COLLECTION")))
        server.enqueue(MockResponse().setBody("""
            {"tripId":"trip-arrive","state":"COMPLETED","paymentMethod":"CASH","paymentStatus":"CASH_COLLECTED",
             "matchingRound":2,"reservationId":"res-1","cashCollection":$cashFact}
        """.trimIndent()))
        val record = repository().confirmCashCollection("trip-arrive", 5L, "driver-a", "res-1", 2, "cash-op").getOrThrow()

        assertEquals(101000L, record.collectedAmountMinor)
        assertEquals("driver-a", record.confirmedByDriverId)
        assertEquals("2026-11-27T08:11:00Z", record.confirmedAt)
        assertEquals("/driver/rides/trip-arrive", server.takeRequest().path)
        val request = server.takeRequest()
        assertEquals("/driver/rides/trip-arrive/cash-collection", request.path)
        val body = json.parseToJsonElement(request.body.readUtf8()).jsonObject
        assertEquals("101000", body.getValue("collectedAmountMinor").jsonPrimitive.content)
        assertEquals("cash-op", body.getValue("operationId").jsonPrimitive.content)
    }

    @Test
    fun cashSnapshotSeparatesDurableAttestationFromLegacySimulatorCapture() = runTest {
        server.enqueue(MockResponse().setBody(cashSnapshot("CAPTURED")))
        server.enqueue(MockResponse().setBody(cashSnapshot("CASH_COLLECTED", cashFact)))
        val repo = repository()

        assertEquals(PaymentReceiptState.Unavailable, repo.getDriverTripById("trip-arrive").getOrThrow()?.paymentReceiptState)
        val payment = repo.getDriverTripById("trip-arrive").getOrThrow()?.paymentReceiptState as PaymentReceiptState.CashCollected
        assertEquals(101000L, payment.collectedAmountMinor)
        assertEquals("driver-a", payment.confirmedByDriverId)
        assertEquals("2026-11-27T08:11:00Z", payment.confirmedAt)
    }

    private fun cashCollectedSnapshot(): String =
        snapshotBody(state = "COMPLETED").dropLast(1) +
            "," + """"paymentMethod":"CASH","paymentStatus":"CASH_COLLECTED",
            "cashCollected":true,"cashCollectedAt":"2026-11-27T08:11:00Z","cashCollection":$cashFact}"""

    @Test
    fun cashCollectedConfirmationPostsTheTripScopedEndpointAndMapsServerTruth() = runTest {
        server.enqueue(MockResponse().setBody(cashSnapshot("CASH_PENDING_COLLECTION")))
        server.enqueue(MockResponse().setBody(cashCollectedSnapshot()))
        val updated = repository().confirmCashCollected("trip-arrive").getOrThrow()

        assertTrue(updated.cashCollected)
        assertEquals("2026-11-27T08:11:00Z", updated.cashCollectedAt)
        val payment = updated.paymentReceiptState as PaymentReceiptState.CashCollected
        assertEquals(101000L, payment.collectedAmountMinor)
        assertEquals("/driver/rides/trip-arrive", server.takeRequest().path)
        val command = server.takeRequest()
        assertEquals("POST", command.method)
        assertEquals("/rides/trip-arrive/cash-collected", command.path)
        assertEquals(0L, command.bodySize)
    }

    @Test
    fun cashCollectedConfirmationIsLocallyIdempotentWhenAlreadyConfirmed() = runTest {
        // An already confirmed server snapshot resolves without a second POST.
        server.enqueue(MockResponse().setBody(cashCollectedSnapshot()))
        val updated = repository().confirmCashCollected("trip-arrive").getOrThrow()

        assertTrue(updated.cashCollected)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun cashCollectedConfirmationRejectsANonCashTripWithoutIssuingTheCommand() = runTest {
        server.enqueue(MockResponse().setBody(snapshotBody(state = "COMPLETED")))
        val error = (repository().confirmCashCollected("trip-arrive")
            .exceptionOrNull() as AppErrorException).error

        assertTrue(error is AppError.Conflict)
        assertEquals(1, server.requestCount)
    }

}
