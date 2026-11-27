package dev.ridehailing.mobile.data.routing

import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.map.GeoPoint
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Repository proofs for `POST /routing/route` against the production HTTP
 * stack. A failure never becomes an empty/straight-line route.
 */
class RealRouteRepositoryTest {

    private val server = MockWebServer()
    private val pickup = GeoPoint(latitude = 10.776889, longitude = 106.700806)
    private val dropoff = GeoPoint(latitude = 10.762622, longitude = 106.690000)

    @Before
    fun setUp() {
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun repository(): RealRouteRepository {
        val config = TransportConfig(
            gatewayBaseUrl = server.url("/").toString(),
            isDebug = false,
            connectTimeoutSeconds = 5,
            readTimeoutSeconds = 10,
            writeTimeoutSeconds = 5,
        )
        val retrofit = HttpClientFactory.createRetrofit(
            config,
            HttpClientFactory.createOkHttpClient(config),
        )
        return RealRouteRepository(retrofit.create(RoutingApiService::class.java))
    }

    private fun body(shape: String): String = """
        {"trip":{"summary":{"length":8.4,"time":780.0},"legs":[{"shape":"$shape"}]}}
    """.trimIndent()

    @Test
    fun `posts pickup then dropoff and maps the route`() = runTest {
        val shape = "_gjaR_gvdiE_ibE_ibE"
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(body(shape))
        )

        val result = repository().getRoute(pickup, dropoff)

        val route = result.getOrThrow()
        assertEquals(2, route.points.size)
        assertEquals(8.4, route.distanceKm, 0.0)
        assertEquals(780.0, route.durationSeconds, 0.0)
        val request = server.takeRequest()
        assertEquals("/routing/route", request.path)
        assertEquals("POST", request.method)
        val json = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
        val locations = json["locations"]!!.jsonArray
        assertEquals(
            pickup.latitude,
            locations[0].jsonObject["lat"]!!.jsonPrimitive.double,
            1e-9,
        )
        assertEquals(
            pickup.longitude,
            locations[0].jsonObject["lon"]!!.jsonPrimitive.double,
            1e-9,
        )
        assertEquals(
            dropoff.latitude,
            locations[1].jsonObject["lat"]!!.jsonPrimitive.double,
            1e-9,
        )
        assertEquals(
            dropoff.longitude,
            locations[1].jsonObject["lon"]!!.jsonPrimitive.double,
            1e-9,
        )
        assertEquals("auto", json["costing"]!!.jsonPrimitive.content)
    }

    @Test
    fun `backend failure returns a typed failure and no route`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(503)
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """{"code":"ROUTING_UNAVAILABLE","message":"Routing unavailable","retryDirective":"DO_NOT_RETRY"}"""
                )
        )

        val result = repository().getRoute(pickup, dropoff)

        assertTrue(result.isFailure)
        assertTrue(
            "Routing failure must be typed.",
            result.exceptionOrNull() is AppErrorException
        )
        assertTrue(result.getOrNull() == null)
    }

    @Test
    fun `malformed success body fails instead of drawing a corrupt route`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"trip":{"legs":[]}}""")
        )

        val result = repository().getRoute(pickup, dropoff)

        assertTrue(result.isFailure)
        assertTrue(result.getOrNull() == null)
    }
}
