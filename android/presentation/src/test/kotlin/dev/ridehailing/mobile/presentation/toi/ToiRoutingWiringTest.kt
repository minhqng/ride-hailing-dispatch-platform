package dev.ridehailing.mobile.presentation.toi

import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendSession
import dev.ridehailing.mobile.presentation.toi.routing.ToiRoutingClient
import dev.ridehailing.mobile.presentation.toi.routing.ToiRoutingMode
import dev.ridehailing.mobile.presentation.toi.routing.ToiRoutingRequest
import dev.ridehailing.mobile.presentation.toi.routing.ToiRoutingResponse
import dev.ridehailing.mobile.presentation.toi.routing.ToiRoutingTransport
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM proofs that the demo routes through the authenticated Gateway with
 * the active role's token. Every request uses [RecordingTransport]; no socket
 * is opened and no token is ever printed.
 */
class ToiRoutingWiringTest {

    @Test
    fun `gateway routing base follows the configured host`() {
        assertEquals(
            "http://10.0.2.2:8080/routing",
            toiRoutingBaseUrl(gateway = "http://10.0.2.2:8080"),
        )
        assertEquals(
            "http://127.0.0.1:8080/routing",
            toiRoutingBaseUrl(gateway = "http://127.0.0.1:8080/"),
        )
    }

    @Test
    fun `an existing routing suffix is not duplicated`() {
        assertEquals(
            "http://127.0.0.1:8080/routing",
            toiRoutingBaseUrl(gateway = "http://127.0.0.1:8080/routing/"),
        )
    }

    @Test
    fun `explicit routing base overrides the gateway`() {
        assertEquals(
            "http://192.168.1.20:8080/routing",
            toiRoutingBaseUrl(
                gateway = "http://10.0.2.2:8080",
                explicitBaseUrl = "http://192.168.1.20:8080/",
            ),
        )
        assertEquals(
            "https://demo.example/routing",
            toiRoutingBaseUrl(
                gateway = "http://10.0.2.2:8080",
                explicitBaseUrl = "https://demo.example/routing",
            ),
        )
    }

    @Test
    fun `local valhalla requires an explicit mode`() {
        assertEquals(
            "http://10.0.2.2:8080/routing",
            toiRoutingBaseUrl(gateway = "http://10.0.2.2:8080"),
        )
        assertEquals(
            ToiRoutingClient.DEFAULT_VALHALLA_BASE_URL,
            toiRoutingBaseUrl(
                gateway = "http://10.0.2.2:8080",
                mode = ToiRoutingMode.LocalValhalla,
            ),
        )
        assertEquals(
            "http://127.0.0.1:8002",
            toiRoutingBaseUrl(
                gateway = "http://10.0.2.2:8080",
                explicitBaseUrl = "http://127.0.0.1:8002/",
                mode = ToiRoutingMode.LocalValhalla,
            ),
        )
    }

    @Test
    fun `active role selects its own token`() {
        val configured = session()

        assertEquals(
            "rider-jwt",
            toiActiveRoutingToken(ToiRole.Rider, configured),
        )
        assertEquals(
            "driver-jwt",
            toiActiveRoutingToken(ToiRole.Driver, configured),
        )
    }

    @Test
    fun `partial or missing session never supplies a token`() {
        val riderOnly = session(driverToken = "")

        assertNull(toiActiveRoutingToken(ToiRole.Rider, riderOnly))
        assertNull(toiActiveRoutingToken(ToiRole.Driver, riderOnly))
        assertNull(toiActiveRoutingToken(ToiRole.Rider, null))
    }

    @Test
    fun `state sends the rider token and keeps it out of request toString`() = runBlocking {
        val transport = RecordingTransport()
        val state = ToiDemoState(
            routingClient = gatewayClient(
                baseUrl = "http://127.0.0.1:8080/routing",
                transport = transport,
            ),
            backendSession = session(gateway = "http://127.0.0.1:8080"),
        )

        state.refreshRoute()

        val request = transport.requests.single()
        assertEquals("http://127.0.0.1:8080/routing/route", request.url)
        assertEquals("Bearer rider-jwt", request.headers["Authorization"])
        assertEquals(ToiRouteState.Ready, state.routeState)
        assertEquals("valhalla", state.routeSource)
        assertFalse(request.toString().contains("rider-jwt"))
    }

    @Test
    fun `state follows the role switch to the driver token`() = runBlocking {
        val transport = RecordingTransport()
        val state = ToiDemoState(
            routingClient = gatewayClient(
                baseUrl = "http://127.0.0.1:8080/routing",
                transport = transport,
            ),
            backendSession = session(gateway = "http://127.0.0.1:8080"),
        )

        state.switchToDriver()
        state.refreshRoute()

        assertEquals(
            "Bearer driver-jwt",
            transport.requests.single().headers["Authorization"],
        )
    }

    @Test
    fun `gateway without both tokens fails closed and keeps the fallback`() = runBlocking {
        val transport = RecordingTransport()
        val state = ToiDemoState(
            routingClient = gatewayClient(
                baseUrl = "http://10.0.2.2:8080/routing",
                transport = transport,
            ),
        )
        val bundledRoute = state.route

        state.refreshRoute()

        assertTrue(transport.requests.isEmpty())
        assertEquals(bundledRoute, state.route)
        assertEquals(ToiRouteState.Fallback, state.routeState)
        assertEquals("demo", state.routeSource)
    }

    @Test
    fun `partial session stays local and never sends its rider token`() = runBlocking {
        val transport = RecordingTransport()
        val state = ToiDemoState(
            routingClient = gatewayClient(
                baseUrl = "http://10.0.2.2:8080/routing",
                transport = transport,
            ),
            backendSession = session(driverToken = ""),
        )

        state.refreshRoute()

        assertTrue(transport.requests.isEmpty())
        assertEquals(ToiRouteState.Fallback, state.routeState)
    }

    @Test
    fun `explicit local routing ignores the backend token`() = runBlocking {
        val transport = RecordingTransport()
        val state = ToiDemoState(
            routingClient = ToiRoutingClient(
                baseUrl = "http://10.0.2.2:8002",
                mode = ToiRoutingMode.LocalValhalla,
                transport = transport,
            ),
            backendSession = session(),
        )

        state.refreshRoute()

        val request = transport.requests.single()
        assertEquals("http://10.0.2.2:8002/route", request.url)
        assertNull(request.headers["Authorization"])
        assertEquals(ToiRouteState.Ready, state.routeState)
    }

    private fun gatewayClient(
        baseUrl: String,
        transport: RecordingTransport,
    ): ToiRoutingClient = ToiRoutingClient(
        baseUrl = baseUrl,
        mode = ToiRoutingMode.Gateway,
        transport = transport,
    )

    private fun session(
        gateway: String = "http://10.0.2.2:8080",
        riderToken: String = "rider-jwt",
        driverToken: String = "driver-jwt",
    ): ToiBackendSession = ToiBackendSession(
        gateway = gateway,
        riderToken = riderToken,
        driverToken = driverToken,
        driverId = "driver-a",
        driverSessionEpoch = 1L,
        driverSessionId = "session-a",
    )

    private class RecordingTransport : ToiRoutingTransport {
        val requests = mutableListOf<ToiRoutingRequest>()

        override fun execute(request: ToiRoutingRequest): ToiRoutingResponse {
            requests += request
            return ToiRoutingResponse(statusCode = 200, body = TRIP_FIXTURE)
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
    }
}
