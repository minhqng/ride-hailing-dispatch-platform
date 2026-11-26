package dev.ridehailing.mobile.presentation.toi.location

import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendRequest
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendResponse
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendSession
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendTransport
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fake HTTP proof for monotonic /driver/location telemetry; no socket. */
class ToiDriverLocationReporterTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `location pings increase sequence and keep unique message ids and epoch`() = runBlocking {
        val transport = FakeTransport(ToiBackendResponse(200, """{"code":"OK"}"""))
        val reporter = ToiDriverLocationReporter(
            gateway = "http://10.0.2.2:8080/",
            driverToken = "driver-jwt",
            deviceSessionId = "session-a",
            sessionEpoch = 7L,
            transport = transport,
        )

        reporter.report(fix(21.0285, 105.8538, accuracy = 8.0)).getOrThrow()
        reporter.report(fix(21.0290, 105.8540, accuracy = 6.0)).getOrThrow()

        assertEquals(1L, reporter.lastSequenceNo)
        val bodies = transport.requests.map { request ->
            json.decodeFromString<ToiDriverLocationBody>(request.body.orEmpty())
        }
        assertEquals(listOf(0L, 1L), bodies.map { it.sequenceNo })
        assertNotEquals(bodies[0].messageId, bodies[1].messageId)
        assertTrue(bodies.all { it.sessionEpoch == 7L })
        assertEquals("session-a", bodies[0].deviceSessionId)
        assertEquals(21.0285, bodies[0].lat, 0.0)
        assertEquals(105.8538, bodies[0].lon, 0.0)
        assertEquals(8.0, bodies[0].accuracyMeters)

        val request = transport.requests.first()
        assertEquals("POST", request.method)
        assertEquals("http://10.0.2.2:8080/driver/location", request.url)
        assertEquals("Bearer driver-jwt", request.headers["Authorization"])
        assertTrue(request.toString().contains("headerNames"))
        assertNull(request.body?.let { body -> body.takeIf { it.contains("driver-jwt") } })
    }

    @Test
    fun `shared client sequence provider stays monotonic across pings`() = runBlocking {
        val transport = FakeTransport(ToiBackendResponse(200, """{"code":"OK"}"""))
        var next = 41L
        val reporter = ToiDriverLocationReporter(
            gateway = "http://10.0.2.2:8080",
            driverToken = "driver-jwt",
            deviceSessionId = "session-a",
            sessionEpoch = 2L,
            transport = transport,
            sequenceProvider = { next++ },
        )

        reporter.report(fix(21.0285, 105.8538)).getOrThrow()
        reporter.report(fix(21.0286, 105.8539)).getOrThrow()

        val sequences = transport.requests.map { request ->
            json.decodeFromString<ToiDriverLocationBody>(request.body.orEmpty()).sequenceNo
        }
        assertEquals(listOf(41L, 42L), sequences)
    }

    @Test
    fun `failed upload still consumes a sequence but reports failure`() = runBlocking {
        val transport = FakeTransport(ToiBackendResponse(503, "busy"))
        val reporter = ToiDriverLocationReporter(
            gateway = "http://10.0.2.2:8080",
            driverToken = "driver-jwt",
            deviceSessionId = "session-a",
            sessionEpoch = 1L,
            transport = transport,
        )

        assertTrue(reporter.report(fix(21.0285, 105.8538)).isFailure)
        assertEquals(0L, reporter.lastSequenceNo)
        assertTrue(reporter.report(fix(21.0285, 105.8538)).isFailure)
        assertEquals(1L, reporter.lastSequenceNo)
    }

    @Test
    fun `reporter is only built for a complete driver session`() {
        val session = ToiBackendSession(
            gateway = "http://10.0.2.2:8080",
            riderToken = "rider-jwt",
            driverToken = "driver-jwt",
            driverId = "driver-a",
            driverSessionEpoch = 3L,
            driverSessionId = "session-a",
        )
        assertTrue(toiDriverLocationReporterFor(session) != null)
        assertNull(toiDriverLocationReporterFor(session.copy(driverToken = "")))
        assertNull(toiDriverLocationReporterFor(session.copy(driverSessionId = "")))
        assertNull(toiDriverLocationReporterFor(null))
    }

    private fun fix(
        latitude: Double,
        longitude: Double,
        accuracy: Double? = null,
    ): ToiLocationFix = ToiLocationFix(
        latitude = latitude,
        longitude = longitude,
        accuracyMeters = accuracy,
        capturedAtMillis = 1_700_000_000_000L,
    )

    private class FakeTransport(
        private val response: ToiBackendResponse,
    ) : ToiBackendTransport {
        val requests = mutableListOf<ToiBackendRequest>()

        override fun execute(request: ToiBackendRequest): ToiBackendResponse {
            synchronized(requests) { requests += request }
            return response
        }
    }
}
