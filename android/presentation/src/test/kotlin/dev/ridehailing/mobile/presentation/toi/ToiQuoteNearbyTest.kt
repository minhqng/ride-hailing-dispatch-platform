package dev.ridehailing.mobile.presentation.toi

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendClient
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendException
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendRequest
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendResponse
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendSession
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendTransport
import java.net.SocketTimeoutException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fake-HTTP proofs for the advisory quote and anonymous nearby projection.
 * Every request goes through [FakeTransport]; no socket is opened.
 */
class ToiQuoteNearbyTest {
    private val pickup = GeoPoint(latitude = 21.0287, longitude = 105.8524)
    private val dropoff = GeoPoint(latitude = 21.0313, longitude = 105.8128)

    @Test
    fun `quote success posts pickup dropoff and rider token`() = runBlocking {
        val transport = FakeTransport { ToiBackendResponse(200, QUOTE_FIXTURE) }
        val client = client(transport)

        val quote = client.getQuote(pickup, dropoff, "CAR", "CASH").getOrThrow()

        assertEquals(QUOTE_ID, quote.quoteId)
        assertEquals(66_600L, quote.fare.amountMinor)
        assertEquals("VND", quote.fare.currency)
        assertEquals("p0-v1", quote.fare.priceVersion)
        assertEquals(4.3, quote.distanceKm, 0.0001)
        assertEquals(11, quote.etaMinutes)

        val request = transport.requests.single()
        assertEquals("POST", request.method)
        assertEquals("http://10.0.2.2:8080/quotes", request.url)
        assertEquals("Bearer rider-jwt", request.headers["Authorization"])
        assertNull(request.headers["Idempotency-Key"])
        assertEquals(4_000, request.connectTimeoutMillis)
        assertEquals(4_000, request.readTimeoutMillis)
        assertTrue(request.body.orEmpty().contains("\"serviceTier\":\"CAR\""))
        assertTrue(request.body.orEmpty().contains("\"paymentMethod\":\"CASH\""))
        assertFalse(request.toString().contains("rider-jwt"))
    }

    @Test
    fun `quote error maps to a stable non-secret failure`() = runBlocking {
        val transport = FakeTransport { ToiBackendResponse(503, ERROR_FIXTURE) }
        val client = client(transport)

        val error = client.getQuote(pickup, dropoff).exceptionOrNull() as ToiBackendException

        assertEquals(503, error.statusCode)
        assertEquals("DEPENDENCY_UNAVAILABLE", error.code)
        assertFalse(error.toString().contains("rider-jwt"))
    }

    @Test
    fun `state hoists a ready quote preview`() = runBlocking {
        val transport = FakeTransport { ToiBackendResponse(200, QUOTE_FIXTURE) }
        val state = backendState(client(transport))

        state.refreshQuote()

        assertEquals(ToiQuoteState.Ready, state.quoteState)
        val preview = state.quotePreview
        assertNotNull(preview)
        assertEquals(66_600L, preview!!.amountMinor)
        assertEquals("4.3 km", state.quoteDistanceLabel)
        assertEquals("11 phút", state.quoteEtaLabel)
        assertEquals(formatVnd(66_600L), state.quoteFareLabel)
        assertEquals(formatVnd(state.fareAmount), state.fareLabel)
    }

    @Test
    fun `quote timeout falls back to the local fare without blocking`() = runBlocking {
        val transport = FakeTransport { throw SocketTimeoutException("quote timeout") }
        val state = backendState(client(transport))
        val localFare = state.fareLabel

        state.refreshQuote()

        assertEquals(ToiQuoteState.Fallback, state.quoteState)
        assertNull(state.quotePreview)
        assertNull(state.quoteFareLabel)
        assertEquals(localFare, state.fareLabel)
    }

    @Test
    fun `create ride never sends the quote id`() = runBlocking {
        val transport = FakeTransport { request ->
            when {
                request.url.endsWith("/quotes") -> ToiBackendResponse(200, QUOTE_FIXTURE)
                request.url.endsWith("/rides") -> ToiBackendResponse(200, TRIP_FIXTURE)
                else -> ToiBackendResponse(404, ERROR_FIXTURE)
            }
        }
        val client = client(transport)

        client.getQuote(pickup, dropoff).getOrThrow()
        client.createRide(pickup, dropoff, "idem-1").getOrThrow()

        val ride = transport.requests.last()
        assertEquals("http://10.0.2.2:8080/rides", ride.url)
        assertFalse(ride.body.orEmpty().contains("quoteId"))
        assertFalse(ride.body.orEmpty().contains(QUOTE_ID))
    }

    @Test
    fun `nearby success posts anonymous query and renders a bucket`() = runBlocking {
        val transport = FakeTransport { ToiBackendResponse(200, NEARBY_FIXTURE) }
        val client = client(transport)

        val nearby = client.getNearbyDrivers(pickup).getOrThrow()

        assertEquals("3-5", nearby.countBucket)
        assertEquals(1, nearby.cells.size)
        assertEquals(4, nearby.cells.single().count)
        assertEquals("3–5 tài xế gần đây", toiNearbyAdvisoryLabel(nearby))

        val request = transport.requests.single()
        assertEquals("GET", request.method)
        assertEquals(
            "http://10.0.2.2:8080/nearby-drivers?lat=21.0287&lon=105.8524&radiusMeters=1000",
            request.url,
        )
        assertEquals("Bearer rider-jwt", request.headers["Authorization"])
        assertEquals(3_000, request.readTimeoutMillis)
    }

    @Test
    fun `nearby state shows the advisory once`() = runBlocking {
        val transport = FakeTransport { ToiBackendResponse(200, NEARBY_FIXTURE) }
        val state = backendState(client(transport))

        state.refreshNearbyDrivers()
        state.refreshNearbyDrivers()

        assertEquals("3–5 tài xế gần đây", state.nearbyAdvisory)
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun `nearby privacy shape ignores driver ids and plates`() = runBlocking {
        val transport = FakeTransport { ToiBackendResponse(200, NEARBY_IDENTITY_FIXTURE) }
        val state = backendState(client(transport))

        state.refreshNearbyDrivers()

        val advisory = state.nearbyAdvisory.orEmpty()
        assertTrue(advisory.isNotEmpty())
        assertFalse(advisory.contains(SECRET_DRIVER_ID))
        assertFalse(advisory.contains(SECRET_PLATE))
        assertFalse(transport.requests.single().toString().contains(SECRET_DRIVER_ID))
    }

    @Test
    fun `nearby empty bucket hides the chip`() = runBlocking {
        val transport = FakeTransport { ToiBackendResponse(200, EMPTY_NEARBY_FIXTURE) }
        val state = backendState(client(transport))

        state.refreshNearbyDrivers()
        state.refreshNearbyDrivers()

        assertNull(state.nearbyAdvisory)
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun `nearby auth and dependency errors hide without retry storm`() = runBlocking {
        listOf(401, 403, 503).forEach { status ->
            val transport = FakeTransport { ToiBackendResponse(status, ERROR_FIXTURE) }
            val state = backendState(client(transport))

            state.refreshNearbyDrivers()
            state.refreshNearbyDrivers()

            assertNull("status $status", state.nearbyAdvisory)
            assertEquals("status $status", 1, transport.requests.size)
        }
    }

    @Test
    fun `nearby transport failure stays hidden and retries only on a new state`() = runBlocking {
        val transport = FakeTransport { throw SocketTimeoutException("nearby timeout") }
        val state = backendState(client(transport))

        state.refreshNearbyDrivers()

        assertNull(state.nearbyAdvisory)
        assertEquals(ToiQuoteState.Idle, state.quoteState)
    }

    private fun client(transport: ToiBackendTransport): ToiBackendClient =
        ToiBackendClient(session = session(), transport = transport)

    private fun backendState(client: ToiBackendClient): ToiDemoState =
        ToiDemoState(backendSession = session(), backendClient = client)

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
            requests += request
            return responder(request)
        }
    }

    private companion object {
        const val QUOTE_ID = "0f1e2d3c-4b5a-6978-8a9b-0c1d2e3f4a5b"
        const val SECRET_DRIVER_ID = "driver-secret-123"
        const val SECRET_PLATE = "29A-99999"

        val QUOTE_FIXTURE = """
            {
              "quoteId": "$QUOTE_ID",
              "fare": {
                "amountMinor": 66600,
                "currency": "VND",
                "priceVersion": "p0-v1",
                "frozenAt": "2026-11-27T08:00:00Z"
              },
              "distanceKm": 4.3,
              "etaMinutes": 11,
              "expiresAt": "2026-11-27T08:05:00Z",
              "quoteVersion": "quote-v1"
            }
        """.trimIndent()

        val TRIP_FIXTURE = """
            {
              "tripId": "11111111-1111-1111-1111-111111111111",
              "state": "MATCHING",
              "statusVersion": 1,
              "pickup": { "latitude": 21.0287, "longitude": 105.8524 },
              "dropoff": { "latitude": 21.0313, "longitude": 105.8128 },
              "fare": { "amountMinor": 66600, "currency": "VND", "priceVersion": "p0-v1" }
            }
        """.trimIndent()

        val NEARBY_FIXTURE = """
            {
              "asOf": "2026-11-27T10:00:00.0000000Z",
              "radiusMeters": 1000,
              "quantizationMeters": 250,
              "minimumCellCount": 3,
              "countBucket": "3-5",
              "cells": [
                { "cellId": "c4792_46741", "latitude": 21.028, "longitude": 105.852,
                  "count": 4, "distanceBucket": "0-250m" }
              ],
              "truncated": false,
              "hintOnly": true,
              "projection": "coarse-cells-v1"
            }
        """.trimIndent()

        val NEARBY_IDENTITY_FIXTURE = """
            {
              "radiusMeters": 1000,
              "countBucket": "3-5",
              "driverId": "$SECRET_DRIVER_ID",
              "plate": "$SECRET_PLATE",
              "cells": [
                { "cellId": "c1", "count": 4, "distanceBucket": "0-250m",
                  "driverId": "$SECRET_DRIVER_ID", "plate": "$SECRET_PLATE" }
              ],
              "truncated": false,
              "hintOnly": true
            }
        """.trimIndent()

        val EMPTY_NEARBY_FIXTURE = """
            {
              "radiusMeters": 1000,
              "minimumCellCount": 3,
              "countBucket": "0",
              "cells": [],
              "truncated": false,
              "hintOnly": true
            }
        """.trimIndent()

        val ERROR_FIXTURE = """
            {
              "code": "DEPENDENCY_UNAVAILABLE",
              "message": "Nearby driver projection is unavailable.",
              "retryDirective": "RETRY_WITH_BACKOFF",
              "correlationId": "test-correlation"
            }
        """.trimIndent()
    }
}
