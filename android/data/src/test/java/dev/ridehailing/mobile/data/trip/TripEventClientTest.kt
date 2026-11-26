package dev.ridehailing.mobile.data.trip

import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import dev.ridehailing.mobile.domain.trip.TripStreamEvent
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** SSE parser/wire proofs against the real OkHttp stack. */
class TripEventClientTest {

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

    private fun client(): TripEventClient {
        val config = TransportConfig(
            gatewayBaseUrl = server.url("/").toString(),
            isDebug = false,
            connectTimeoutSeconds = 5,
            readTimeoutSeconds = 5,
            writeTimeoutSeconds = 5
        )
        return TripEventClient(HttpClientFactory.createOkHttpClient(config), config.gatewayBaseUrl)
    }

    private val snapshotJson = """
        {
          "tripId": "trip-stream",
          "state": "IN_PROGRESS",
          "statusVersion": 4,
          "pickup": {"latitude": 10.772, "longitude": 106.698},
          "dropoff": {"latitude": 10.818, "longitude": 106.652},
          "fare": {"amountMinor": 101000, "currency": "VND", "priceVersion": "p0-v1", "frozenAt": "2026-11-27T08:00:00Z"},
          "matchingRound": 1,
          "assignedDriverId": "driver-a",
          "reservationId": "res-1",
          "createdAt": "2026-11-27T08:00:00Z",
          "lastUpdatedAt": "2026-11-27T08:05:00Z"
        }
    """.trimIndent()

    @Test
    fun `rider stream parses snapshot and heartbeat frames`() = runTest {
        val compact = snapshotJson.lines().joinToString("")
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody("event: snapshot\ndata: $compact\n\nevent: heartbeat\ndata: {}\n\n")
        )

        val events = client().events("trip-stream", asDriver = false).toList()

        assertEquals(2, events.size)
        val snapshot = events[0] as TripStreamEvent.Snapshot
        assertEquals("IN_PROGRESS", snapshot.snapshot.state)
        assertEquals(101000L, snapshot.snapshot.fareAmountMinor)
        assertEquals(4L, snapshot.snapshot.statusVersion)
        assertEquals(TripStreamEvent.Heartbeat, events[1])
        val request = server.takeRequest()
        assertEquals("/rides/trip-stream/events", request.path)
        assertEquals("text/event-stream", request.getHeader("Accept"))
    }

    @Test
    fun `driver stream uses the driver event path`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody("event: heartbeat\ndata: {}\n\n")
        )

        val events = client().events("trip-stream", asDriver = true).toList()

        assertEquals(listOf(TripStreamEvent.Heartbeat), events)
        assertEquals("/driver/rides/trip-stream/events", server.takeRequest().path)
    }

    @Test
    fun `non-2xx stream ends with an IOException for reconnect`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(404)
                .setBody("""{"code":"ACTIVE_TRIP_NOT_FOUND","message":"x","retryDirective":"DO_NOT_RETRY"}""")
        )

        val failure = runCatching { client().events("trip-stream", asDriver = false).toList() }
            .exceptionOrNull()

        assertTrue(failure is java.io.IOException)
        assertTrue(failure!!.message!!.contains("404"))
    }
}
