package dev.ridehailing.mobile.presentation.toi.routing

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.presentation.toi.ToiRouteState
import dev.ridehailing.mobile.presentation.toi.resolveToiRoute
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Gateway routing proofs. Every request goes through [FakeTransport]; no socket
 * is opened, so URL/auth/status handling is deterministic on the JVM.
 */
class ToiRoutingGatewayTest {
    private val pickup = GeoPoint(latitude = 21.0287, longitude = 105.8524)
    private val dropoff = GeoPoint(latitude = 21.0313, longitude = 105.8128)

    @Test
    fun `gateway actions join the routing base url`() = runBlocking {
        val transport = FakeTransport()
        val client = gatewayClient(transport = transport)

        assertTrue(client.route(pickup, dropoff).isSuccess)
        assertTrue(client.matrix(listOf(pickup), listOf(dropoff)).isSuccess)
        assertTrue(client.traceRoute(listOf(pickup, dropoff)).isSuccess)

        assertEquals(
            listOf(
                "http://10.0.2.2:8080/routing/route",
                "http://10.0.2.2:8080/routing/sources_to_targets",
                "http://10.0.2.2:8080/routing/trace_route",
            ),
            transport.requests.map { it.url },
        )
    }

    @Test
    fun `trailing slash does not duplicate the path separator`() = runBlocking {
        val transport = FakeTransport()
        val client = gatewayClient(
            baseUrl = "http://10.0.2.2:8080/routing///",
            transport = transport,
        )

        client.route(pickup, dropoff)

        assertEquals("http://10.0.2.2:8080/routing/route", transport.requests.single().url)
    }

    @Test
    fun `gateway sends the configured bearer token`() = runBlocking {
        val transport = FakeTransport()
        val client = gatewayClient(token = "rider-jwt", transport = transport)

        client.route(pickup, dropoff)

        val request = transport.requests.single()
        assertEquals("Bearer rider-jwt", request.headers["Authorization"])
        assertFalse(request.toString().contains("rider-jwt"))
    }

    @Test
    fun `per call token overrides the constructor token`() = runBlocking {
        val transport = FakeTransport()
        val client = gatewayClient(token = "rider-jwt", transport = transport)

        client.route(pickup, dropoff, token = "driver-jwt")

        assertEquals("Bearer driver-jwt", transport.requests.single().headers["Authorization"])
    }

    @Test
    fun `gateway without a token fails closed without an http call`() = runBlocking {
        val transport = FakeTransport()
        val client = gatewayClient(token = null, transport = transport)

        val result = client.route(pickup, dropoff)

        assertTrue(result.isFailure)
        val error = result.exceptionOrNull() as ToiRoutingException
        assertEquals(ToiRoutingClient.CODE_TOKEN_REQUIRED, error.code)
        assertEquals(0, error.statusCode)
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun `explicit local valhalla mode keeps the direct url and never sends auth`() = runBlocking {
        val transport = FakeTransport()
        val client = ToiRoutingClient(
            baseUrl = ToiRoutingClient.DEFAULT_VALHALLA_BASE_URL,
            mode = ToiRoutingMode.LocalValhalla,
            bearerToken = "must-not-leak",
            transport = transport,
        )

        val result = client.route(pickup, dropoff)

        assertTrue(result.isSuccess)
        val request = transport.requests.single()
        assertEquals("http://10.0.2.2:8002/route", request.url)
        assertNull(request.headers["Authorization"])
    }

    @Test
    fun `gateway 2xx body parses unchanged`() = runBlocking {
        val transport = FakeTransport(statusCode = 200, body = TRIP_FIXTURE)
        val client = gatewayClient(transport = transport)

        val route = client.route(pickup, dropoff).getOrThrow()

        assertEquals(4.913, route.distanceKm, 0.0)
        assertEquals(341.0, route.durationSeconds, 0.0)
        assertEquals(2, route.points.size)
    }

    @Test
    fun `gateway 503 envelope maps to failure`() = runBlocking {
        val transport = FakeTransport(
            statusCode = 503,
            body = errorEnvelope("ROUTING_UPSTREAM_ERROR", "RETRY_WITH_BACKOFF"),
        )
        val client = gatewayClient(transport = transport)

        val error = client.route(pickup, dropoff).exceptionOrNull() as ToiRoutingException

        assertEquals(503, error.statusCode)
        assertEquals("ROUTING_UPSTREAM_ERROR", error.code)
        assertEquals("RETRY_WITH_BACKOFF", error.retryDirective)
    }

    @Test
    fun `gateway 504 envelope maps to failure`() = runBlocking {
        val transport = FakeTransport(
            statusCode = 504,
            body = errorEnvelope("ROUTING_TIMEOUT", "RETRY_WITH_BACKOFF"),
        )
        val client = gatewayClient(transport = transport)

        val error = client.route(pickup, dropoff).exceptionOrNull() as ToiRoutingException

        assertEquals(504, error.statusCode)
        assertEquals("ROUTING_TIMEOUT", error.code)
        assertEquals("RETRY_WITH_BACKOFF", error.retryDirective)
    }

    @Test
    fun `gateway failure never echoes the bearer token`() = runBlocking {
        val transport = FakeTransport(
            statusCode = 503,
            body = errorEnvelope("ROUTING_UNAVAILABLE", "RETRY_WITH_BACKOFF"),
        )
        val client = gatewayClient(token = "secret-jwt", transport = transport)

        val error = client.route(pickup, dropoff).exceptionOrNull() as ToiRoutingException

        assertFalse(error.message.orEmpty().contains("secret-jwt"))
        assertFalse(error.toString().contains("secret-jwt"))
    }

    @Test
    fun `503 keeps the bundled polyline fallback`() = runBlocking {
        val fallback = listOf(pickup, dropoff)
        val transport = FakeTransport(
            statusCode = 503,
            body = errorEnvelope("ROUTING_UNAVAILABLE", "RETRY_WITH_BACKOFF"),
        )
        val client = gatewayClient(transport = transport)

        val resolution = resolveToiRoute(
            fallbackRoute = fallback,
            fallbackDistanceKm = 4.3,
            fallbackDurationSeconds = 12.0,
            result = client.route(pickup, dropoff),
        )

        assertEquals(ToiRouteState.Fallback, resolution.state)
        assertEquals("demo", resolution.source)
        assertEquals(fallback, resolution.points)
        assertEquals(4.3, resolution.distanceKm, 0.0)
    }

    @Test
    fun `504 keeps the bundled polyline fallback`() = runBlocking {
        val fallback = listOf(pickup, dropoff)
        val transport = FakeTransport(
            statusCode = 504,
            body = errorEnvelope("ROUTING_TIMEOUT", "RETRY_WITH_BACKOFF"),
        )
        val client = gatewayClient(transport = transport)

        val resolution = resolveToiRoute(
            fallbackRoute = fallback,
            fallbackDistanceKm = 4.3,
            fallbackDurationSeconds = 12.0,
            result = client.route(pickup, dropoff),
        )

        assertEquals(ToiRouteState.Fallback, resolution.state)
        assertEquals(fallback, resolution.points)
    }

    @Test
    fun `default timeout stays in the eight to ten second band`() = runBlocking {
        val transport = FakeTransport()
        val client = gatewayClient(transport = transport)

        client.route(pickup, dropoff)

        val request = transport.requests.single()
        assertTrue(request.connectTimeoutMillis in 8_000..10_000)
        assertTrue(request.readTimeoutMillis in 8_000..10_000)
    }

    private fun gatewayClient(
        baseUrl: String = "http://10.0.2.2:8080/routing",
        token: String? = "rider-jwt",
        transport: FakeTransport,
    ): ToiRoutingClient = ToiRoutingClient(
        baseUrl = baseUrl,
        mode = ToiRoutingMode.Gateway,
        bearerToken = token,
        transport = transport,
    )

    private class FakeTransport(
        private val statusCode: Int = 200,
        private val body: String? = null,
    ) : ToiRoutingTransport {
        val requests = mutableListOf<ToiRoutingRequest>()

        override fun execute(request: ToiRoutingRequest): ToiRoutingResponse {
            requests += request
            val responseBody = body ?: if (request.url.endsWith("/sources_to_targets")) {
                ToiRoutingGatewayTest.MATRIX_FIXTURE
            } else {
                ToiRoutingGatewayTest.TRIP_FIXTURE
            }
            return ToiRoutingResponse(statusCode = statusCode, body = responseBody)
        }
    }

    private companion object {
        const val TRIP_FIXTURE = """
            {
              "trip": {
                "summary": {"length": 4.913, "time": 341},
                "legs": [
                  {"shape": "wtnbg@_~u{hEoaD~ilA", "maneuvers": []}
                ]
              }
            }
        """

        const val MATRIX_FIXTURE = """
            {
              "sources_to_targets": [
                [{"time": 194, "distance": 2.082}]
              ]
            }
        """

        fun errorEnvelope(code: String, retryDirective: String): String = """
            {
              "code": "$code",
              "message": "Routing service is temporarily unavailable.",
              "retryDirective": "$retryDirective",
              "correlationId": "test-correlation"
            }
        """
    }
}
